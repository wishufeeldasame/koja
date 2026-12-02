package koja.engine;

import java.io.IOException;
import java.nio.channels.ClosedByInterruptException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.DoubleConsumer;
import koja.core.ClauseSplitter;
import koja.core.Glossary;
import koja.core.Project;
import koja.core.ProjectFiles;
import koja.core.ProjectStore;
import koja.core.SegmentRows;
import koja.core.StructuredRows;
import koja.core.StageStore;
import koja.core.StageStore.DiarResult;
import koja.core.StageStore.RowsResult;
import koja.core.StageStore.SttResult;
import koja.core.StageStore.Turn;
import koja.core.TranslationValidator;
import koja.runtime.ProjectLock;

/**
 * 단계를 순서대로 하나씩 돌린다: STT → stt.json, 화자 구분 → diar.json, 그 뒤 화자를 구간에 붙이고 행을 만들어 project.json에 저장.
 * LLM을 주면 행은 5단계 구조화(rows.json, D-053~D-055·D-073)로, 안 주면 M2 방식(구간 1개 = 행 1개, D-071)으로 만든다.
 * stages.<단계>.done이고 결과 파일이 있으면 그 단계는 건너뛴다(중간에 멈춘 뒤 다시 돌리기).
 * 행은 STT나 화자 구분을 새로 돌렸거나 stages.rows가 없을 때만 다시 만든다. 그 밖에는 사람이 고친 행을 그대로 둔다.
 * 번역 LLM을 주면 행 뒤에 7단계 번역(translation.json, D-080·D-081)으로 ja가 빈 한국어 행을 채운다. 행을 다시 만들면 번역도 다시 한다.
 */
public final class Pipeline {
    public static final String STT = "stt";
    public static final String DIAR = "diar";
    public static final String ROWS = "rows";
    public static final String TRANSLATE = "translate";
    /** M2 행 만들기(구간 1개 = 행 1개, D-071). M3 구조화가 이 단계를 대신한다. */
    static final String ROWS_ENGINE = "segment-1to1";
    /** 발언이 없어 LLM 없이 만든 빈 구조화 결과. */
    static final String EMPTY_ROWS_ENGINE = "structure-empty";
    /** 번역할 행이 없어 LLM 없이 끝낸 번역. */
    static final String EMPTY_TRANSLATE_ENGINE = "translate-empty";

    /** 엔진은 단계 직전에 연다. 서버를 띄우는 데 실패할 수 있어 IOException을 던진다. */
    @FunctionalInterface
    public interface Opener<E extends Engine> {
        E open() throws IOException;
    }

    /** 단계 이름(STT, DIAR)과 진행률. */
    @FunctionalInterface
    public interface Listener {
        void progress(String stage, double fraction);
    }

    // 실행 전체(읽기~마지막 저장)를 앱 전체에서 하나로 묶는다. 엔진이 한 번에 하나만 열리고(절대 규칙 5),
    // 같은 프로젝트를 두 실행이 동시에 고쳐 stt.json과 project.json이 서로 다른 실행을 가리키는 일도 막는다.
    private static final ReentrantLock RUN = new ReentrantLock();

    private Pipeline() {}

    /**
     * 단계를 다시 돌릴 때는 먼저 그 단계와 rows의 완료 표시를 지워 저장하므로, 어디서 멈춰도 다음 실행이 어긋난 결과를 완료로 보지 않는다.
     * 취소(스레드 interrupt)는 단계 사이·저장 중에 와도 InterruptedException으로 끝난다. 다른 실행이 돌고 있으면 끝날 때까지 기다린다.
     * 진행률 콜백 안에서 다시 부르면 IllegalStateException(엔진을 연 채 다른 엔진을 열게 된다).
     */
    public static Project run(Path projectFile, Opener<? extends Transcriber> stt, Opener<? extends Diarizer> diar,
            Listener listener) throws IOException, InterruptedException {
        return run(projectFile, stt, diar, null, listener);
    }

    /** llm이 null이면 M2 행 만들기. 아니면 행을 만들 때 5단계 구조화를 돌린다(화자 구분 엔진을 내린 뒤 연다, 절대 규칙 5). */
    public static Project run(Path projectFile, Opener<? extends Transcriber> stt, Opener<? extends Diarizer> diar,
            Opener<? extends LlmClient> llm, Listener listener) throws IOException, InterruptedException {
        return run(projectFile, stt, diar, llm, null, null, listener);
    }

    /**
     * translator가 null이 아니면 행 뒤에 7단계 번역을 돌린다. translator가 llm과 같은 Opener 객체면(같은 모델) 구조화에 연
     * 엔진을 닫지 않고 번역까지 이어 쓴다(D-081). 다르면 구조화 엔진을 닫은 뒤 번역 엔진을 연다(절대 규칙 5).
     * project.json의 glossary를 쓰고, glossaryDir은 사용자 용어집 폴더(null이면 내장만, D-079).
     */
    public static Project run(Path projectFile, Opener<? extends Transcriber> stt, Opener<? extends Diarizer> diar,
            Opener<? extends LlmClient> llm, Opener<? extends LlmClient> translator, Path glossaryDir, Listener listener)
            throws IOException, InterruptedException {
        return runInternal(projectFile, stt, diar, llm, translator, false, null, glossaryDir, null, listener);
    }

    /**
     * 설정에서 고른 용어집으로 7단계 번역을 돌린다(D-087). {@code glossaryId}가 null이거나 비면 용어집 없이 번역한다.
     * 번역이 실행되면 실제로 쓴 용어집 id를 {@code translation.json}과 {@code project.json}에 함께 기록하고,
     * 번역이 이미 완료돼 건너뛰면 {@code project.glossary()}는 바꾸지 않는다.
     */
    public static Project run(Path projectFile, Opener<? extends Transcriber> stt, Opener<? extends Diarizer> diar,
            Opener<? extends LlmClient> llm, Opener<? extends LlmClient> translator, String glossaryId, Path glossaryDir,
            Listener listener) throws IOException, InterruptedException {
        return runInternal(projectFile, stt, diar, llm, translator, true, glossaryId, glossaryDir, null, listener);
    }

    /**
     * 실행 전 승인한 스냅샷의 지문({@code expectedStamp})을 함께 검증한다(D-087).
     * 확인창·모델 다운로드 사이에 다른 창이 {@code project.json}을 바꿨으면 단계를 시작하기 전에
     * {@link ProjectStore.ConflictException}으로 중단한다.
     */
    public static Project run(Path projectFile, Opener<? extends Transcriber> stt, Opener<? extends Diarizer> diar,
            Opener<? extends LlmClient> llm, Opener<? extends LlmClient> translator, String glossaryId, Path glossaryDir,
            String expectedStamp, Listener listener) throws IOException, InterruptedException {
        return runInternal(projectFile, stt, diar, llm, translator, true, glossaryId, glossaryDir, expectedStamp, listener);
    }

    private static Project runInternal(Path projectFile, Opener<? extends Transcriber> stt,
            Opener<? extends Diarizer> diar, Opener<? extends LlmClient> llm, Opener<? extends LlmClient> translator,
            boolean overrideGlossary, String glossaryId, Path glossaryDir, String expectedStamp, Listener listener)
            throws IOException, InterruptedException {
        if (RUN.isHeldByCurrentThread()) {
            throw new IllegalStateException("파이프라인 실행 중에 다시 실행할 수 없습니다");
        }
        RUN.lockInterruptibly();
        try {
            return runStages(projectFile, stt, diar, llm, translator, overrideGlossary, glossaryId, glossaryDir,
                    expectedStamp, listener);
        } catch (ClosedByInterruptException e) {
            InterruptedException ie = new InterruptedException("저장 중 취소");
            ie.initCause(e);
            throw ie;
        } finally {
            RUN.unlock();
        }
    }

    private static Project runStages(Path projectFile, Opener<? extends Transcriber> stt,
            Opener<? extends Diarizer> diar, Opener<? extends LlmClient> llm, Opener<? extends LlmClient> translator,
            boolean overrideGlossary, String glossaryId, Path glossaryDir, String expectedStamp, Listener listener)
            throws IOException, InterruptedException {
        Path dir = projectFile.toAbsolutePath().getParent();
        Path audio = dir.resolve(ProjectFiles.AUDIO);
        Path sttFile = dir.resolve(ProjectFiles.STT);
        Path diarFile = dir.resolve(ProjectFiles.DIAR);
        ProjectSession session = ProjectSession.load(projectFile, expectedStamp);
        Project project = session.project();

        SttResult sttResult;
        boolean newStt = !done(project, STT, sttFile);
        if (!newStt) {
            sttResult = StageStore.loadStt(sttFile);
        } else {
            // 결과 파일을 쓰기 전에 옛 완료 표시를 지워 둔다. 새 stt.json 저장 뒤 project.json 저장 전에 멈추면
            // 옛 stages.stt·rows가 새 구간 id를 가리키는 채로 남는다. 옛 행은 옛 구간 id를 가리키므로 rows도 지운다.
            project = invalidate(project, session, STT);
            // 엔진 시작(서버 기동은 최대 몇 분)이 앞 단계 100%로 보이지 않게 먼저 알린다.
            listener.progress(STT, -1);
            try (Transcriber t = open(stt)) {
                sttResult = t.transcribe(audio, progress(listener, STT));
            }
            checkInterrupt();
            project = withStage(project, STT, sttResult.engine());
            session.saveWithStageFile(project, () -> StageStore.saveStt(sttResult, sttFile));
        }

        DiarResult diarResult;
        boolean newDiar = !done(project, DIAR, diarFile);
        if (!newDiar) {
            diarResult = StageStore.loadDiar(diarFile);
        } else {
            checkInterrupt();
            project = invalidate(project, session, DIAR);
            listener.progress(DIAR, -1);
            try (Diarizer d = open(diar)) {
                diarResult = d.diarize(audio, progress(listener, DIAR));
            }
            checkInterrupt();
            session.verifyUnchanged();
            StageStore.saveDiar(diarResult, diarFile);
            // done 표시와 화자표 초기화는 같은 저장으로 한다. 사이에서 멈추면 다시 돌릴 때 초기화를 건너뛰어 옛 확정 이름이 남는다.
            project = withStage(project, DIAR, diarResult.engine());
        }

        checkInterrupt();
        project = withSpeakers(project, sttResult, diarResult, newDiar);
        try (LlmSession structuring = new LlmSession(llm)) {
            if (newDiar || !rowsDone(project, projectFile)) {
                // 옛 번역 완료 표시가 새 행을 가리키지 않게 행을 만들기 전에 지운다.
                if (project.stages() != null && project.stages().containsKey(TRANSLATE)) {
                    project = withoutStages(project, TRANSLATE);
                    session.save(project);
                }
                project = llm == null ? withRows(withStage(project, ROWS, ROWS_ENGINE))
                        : structure(project, session, newStt || newDiar, diarResult, structuring,
                                dir.resolve(ProjectFiles.ROWS), listener);
            }
            if (translator != null && !done(project, TRANSLATE, dir.resolve(ProjectFiles.TRANSLATION))) {
                // 번역은 몇 분 걸린다. 여기서 멈춰도 다음 실행이 구조화를 다시 하지 않게 행을 먼저 저장한다.
                if (!project.equals(session.project())) {
                    session.save(project);
                }
                if (translator == llm) {
                    project = translate(project, session, structuring, overrideGlossary, glossaryId, glossaryDir, listener);
                } else {
                    structuring.close();
                    try (LlmSession s = new LlmSession(translator)) {
                        project = translate(project, session, s, overrideGlossary, glossaryId, glossaryDir, listener);
                    }
                }
            }
        }
        if (!project.equals(session.project())) {
            session.save(project);
        }
        return project;
    }

    /** 7단계: ja가 빈 한국어 행만 번역해 translation.json → project.json 행 ja(D-080). 용어집은 LLM을 열기 전에 읽는다. */
    private static Project translate(Project p, ProjectSession session, LlmSession llm, boolean overrideGlossary,
            String glossaryId, Path glossaryDir, Listener listener) throws IOException, InterruptedException {
        Path dir = session.file.toAbsolutePath().getParent();
        checkInterrupt();
        Glossary glossary = Glossary.load(overrideGlossary ? glossaryId : p.glossary(), glossaryDir);
        // 새 translation.json을 쓰기 전에 옛 완료 표시를 지운다. 사이에 멈추면 옛 표시가 새 파일을 완료로 보이게 한다.
        if (p.stages() != null && p.stages().containsKey(TRANSLATE)) {
            p = withoutStages(p, TRANSLATE);
            session.save(p);
        }
        listener.progress(TRANSLATE, -1);
        String engine = EMPTY_TRANSLATE_ENGINE;
        Translator.Result r = null;
        // 번역할 행이 없으면 LLM을 열지 않는다(모델 다운로드·서버 기동 낭비).
        if (p.rows().stream().anyMatch(TranslationValidator::needsTranslation)) {
            LlmClient c = llm.get();
            engine = c.name();
            r = Translator.run(c, p.rows(), p.speakers(), glossary, progress(listener, TRANSLATE));
        }
        checkInterrupt();
        List<StageStore.RowJa> out = r == null ? List.of()
                : r.translations().entrySet().stream().map(e -> new StageStore.RowJa(e.getKey(), e.getValue())).toList();
        StageStore.TranslationResult translationResult = new StageStore.TranslationResult(
                StageStore.CURRENT_VERSION, engine, glossary.id(), out);
        Project q = withStage(p, TRANSLATE, engine);
        String savedGlossary = overrideGlossary ? glossary.id() : q.glossary();
        Project translated = new Project(q.version(), q.source(), q.meta(), q.videoType(), q.speakers(), q.sttSegments(),
                r == null ? q.rows() : r.rows(), q.ignoredSegIds(), savedGlossary, q.stages());
        // 다른 창이 번역 도중 project.json을 저장했으면 덮어쓰지 않고 충돌을 알린다(D-087).
        session.saveWithStageFile(translated,
                () -> StageStore.saveTranslation(translationResult, dir.resolve(ProjectFiles.TRANSLATION)));
        return translated;
    }

    @FunctionalInterface
    private interface IoAction {
        void run() throws IOException;
    }

    /** project.json의 디스크 지문과 공용 쓰기 잠금({@link ProjectLock})으로 다른 창 저장과의 충돌을 막는다. */
    private static final class ProjectSession {
        private final Path file;
        private String stamp;
        private Project current;

        private ProjectSession(Path file, ProjectStore.Loaded loaded) {
            this.file = file;
            this.stamp = loaded.sha256();
            this.current = loaded.project();
        }

        static ProjectSession load(Path file, String expectedStamp) throws IOException, InterruptedException {
            try (ProjectLock ignored = ProjectLock.acquire(file)) {
                ProjectStore.Loaded loaded = ProjectStore.loadWithStamp(file);
                if (expectedStamp != null && !expectedStamp.equals(loaded.sha256())) {
                    throw new ProjectStore.ConflictException(
                            "다른 창이나 작업에서 project.json이 변경되어 처리를 계속할 수 없습니다. 프로젝트를 다시 열어 최신 내용을 확인하세요.");
                }
                return new ProjectSession(file, loaded);
            }
        }

        Project project() {
            return current;
        }

        void verifyUnchanged() throws IOException, InterruptedException {
            try (ProjectLock ignored = ProjectLock.acquire(file)) {
                ProjectStore.verifyUnchanged(file, stamp);
            }
        }

        void save(Project next) throws IOException, InterruptedException {
            try (ProjectLock ignored = ProjectLock.acquire(file)) {
                stamp = ProjectStore.saveIfUnchanged(next, file, stamp);
                current = next;
            }
        }

        void saveWithStageFile(Project next, IoAction writeStageFile) throws IOException, InterruptedException {
            try (ProjectLock ignored = ProjectLock.acquire(file)) {
                ProjectStore.verifyUnchanged(file, stamp);
                writeStageFile.run();
                stamp = ProjectStore.saveIfUnchanged(next, file, stamp);
                current = next;
            }
        }
    }

    /** 단계 사이에 엔진을 이어 쓰려고 연 LLM을 잡아 둔다. 처음 get()에서 연다(D-081). */
    private static final class LlmSession implements AutoCloseable {
        private final Opener<? extends LlmClient> opener;
        private LlmClient client;

        LlmSession(Opener<? extends LlmClient> opener) {
            this.opener = opener;
        }

        LlmClient get() throws IOException, InterruptedException {
            if (client == null) {
                client = open(opener);
            }
            return client;
        }

        @Override
        public void close() throws IOException {
            LlmClient c = client;
            client = null;
            if (c != null) {
                c.close();
            }
        }
    }

    /** 5단계: 단위 분할(D-054) → LLM 구조화 → rows.json → project.json 행·무시 목록 투영(D-073). */
    private static Project structure(Project p, ProjectSession session, boolean fresh, DiarResult diar,
            LlmSession llm, Path rowsFile, Listener listener) throws IOException, InterruptedException {
        checkInterrupt();
        if (fresh) {
            // 구조화는 몇 분 걸린다. 여기서 멈춰도 다음 실행이 화자 구분을 다시 하지 않게 화자표·완료 표시를 먼저 저장한다.
            // 옛 행은 이번 STT·화자 구분의 구간 id·화자표와 맞지 않으므로 같이 저장하지 않는다(rows는 이미 미완료 표시).
            p = new Project(p.version(), p.source(), p.meta(), p.videoType(), p.speakers(), p.sttSegments(), List.of(),
                    List.of(), p.glossary(), p.stages());
            session.save(p);
        }
        Map<String, String> ids = SpeakerMatching.speakerIds(diar.turns());
        List<Turn> turns = diar.turns().stream().map(t -> new Turn(t.startMs(), t.endMs(), ids.get(t.speaker()))).toList();
        List<StageStore.Unit> units = ClauseSplitter.split(p.sttSegments(), turns);
        listener.progress(ROWS, -1);
        RowsResult rows;
        if (units.isEmpty()) {
            // 발언이 없으면 LLM을 열지 않는다(모델 다운로드·서버 기동 낭비).
            rows = Structurer.empty(EMPTY_ROWS_ENGINE, p.videoType()).rows();
        } else {
            rows = Structurer.run(llm.get(), units, p.videoType(), progress(listener, ROWS)).rows();
        }
        checkInterrupt();
        // 새 rows.json을 쓰기 전에 옛 완료 표시를 지워 둔다. 저장 사이에 멈추면 옛 행이 새 단계 파일을 가리킨 채 완료로 남는다(D-071).
        if (p.stages() != null && p.stages().containsKey(ROWS)) {
            p = withoutStages(p, ROWS);
            session.save(p);
        }
        StructuredRows.Projection out = StructuredRows.project(rows.rows(), rows.ignoredUnitIds(), rows.units(), p.speakers());
        Project q = withStage(p, ROWS, rows.engine());
        // 자동 판별 유형은 rows.json에만 둔다. project.json videoType은 사용자가 지정한 값이라 다음 실행에서도 고정한다.
        Project structured = new Project(q.version(), q.source(), q.meta(), q.videoType(), q.speakers(), q.sttSegments(),
                out.rows(), out.ignoredSegIds(), q.glossary(), q.stages());
        session.saveWithStageFile(structured, () -> StageStore.saveRows(rows, rowsFile));
        return structured;
    }

    // LocalServer.start는 시작 중 interrupt를 CancellationException으로 알린다. 취소 계약(D-049)대로 InterruptedException으로 바꾼다.
    private static <E extends Engine> E open(Opener<? extends E> opener) throws IOException, InterruptedException {
        try {
            return opener.open();
        } catch (CancellationException e) {
            Thread.interrupted();
            InterruptedException ie = new InterruptedException("엔진 시작 취소");
            ie.initCause(e);
            throw ie;
        }
    }

    private static void checkInterrupt() throws InterruptedException {
        if (Thread.interrupted()) {
            throw new InterruptedException("취소");
        }
    }

    /** 다음 실행에서 이 단계를 돌려야 하는지. UI가 그 단계에 필요한 모델만 받는 데 쓴다. */
    public static boolean pending(Path projectFile, Project p, String stage) {
        Path dir = projectFile.toAbsolutePath().getParent();
        // 행을 다시 만들면 번역 완료 표시도 지우므로 번역도 다시 한다(runStages와 같은 조건).
        if (TRANSLATE.equals(stage) && rebuildsRows(projectFile, p)) {
            return true;
        }
        String file = switch (stage) {
            case STT -> ProjectFiles.STT;
            case TRANSLATE -> ProjectFiles.TRANSLATION;
            default -> ProjectFiles.DIAR;
        };
        return !done(p, stage, dir.resolve(file));
    }

    /** 다음 실행이 rows를 새로 만드는지(사람이 고친 행이 바뀐다). runStages의 조건과 같다. */
    public static boolean rebuildsRows(Path projectFile, Project p) {
        return pending(projectFile, p, STT) || pending(projectFile, p, DIAR) || !rowsDone(p, projectFile);
    }

    /**
     * 구조화 행은 rows.json이 있어야 완료다. 일부만 무시된 구간은 rows.json에만 남아 project.json으로 되살릴 수 없다(D-073).
     * 파일이 없으면 다시 만들 대상이 되고, 처리 창은 rebuildsRows로 사람이 고친 행을 덮기 전에 묻는다.
     */
    private static boolean rowsDone(Project p, Path projectFile) {
        Project.Stage s = p.stages() == null ? null : p.stages().get(ROWS);
        Path file = s == null || ROWS_ENGINE.equals(s.engine()) ? projectFile
                : projectFile.toAbsolutePath().resolveSibling(ProjectFiles.ROWS);
        return done(p, ROWS, file);
    }

    private static boolean done(Project p, String stage, Path file) {
        Project.Stage s = p.stages() == null ? null : p.stages().get(stage);
        return s != null && s.done() && Files.isRegularFile(file);
    }

    private static DoubleConsumer progress(Listener listener, String stage) {
        return f -> listener.progress(stage, f);
    }

    /** 단계를 다시 돌리기 전에 그 단계와 rows·translate 완료 표시를 지워 저장한다. 지울 것이 없으면 저장하지 않는다. */
    private static Project invalidate(Project p, ProjectSession session, String stage)
            throws IOException, InterruptedException {
        Map<String, Project.Stage> stages = p.stages() == null ? Map.of() : p.stages();
        if (!stages.containsKey(stage) && !stages.containsKey(ROWS) && !stages.containsKey(TRANSLATE)) {
            return p;
        }
        Project cleared = withoutStages(p, stage, ROWS, TRANSLATE);
        session.save(cleared);
        return cleared;
    }

    private static Project withoutStages(Project p, String... remove) {
        Map<String, Project.Stage> stages = new LinkedHashMap<>(p.stages() == null ? Map.of() : p.stages());
        for (String stage : remove) {
            stages.remove(stage);
        }
        return new Project(p.version(), p.source(), p.meta(), p.videoType(), p.speakers(), p.sttSegments(), p.rows(),
                p.ignoredSegIds(), p.glossary(), Map.copyOf(stages));
    }

    /** 모든 구간을 행으로 쓰므로 무시 목록은 비운다(절대 규칙 1: 구간마다 행 또는 무시 목록에 한 번씩). */
    private static Project withRows(Project p) {
        return new Project(p.version(), p.source(), p.meta(), p.videoType(), p.speakers(), p.sttSegments(),
                SegmentRows.build(p.sttSegments(), p.speakers()), List.of(), p.glossary(), p.stages());
    }

    private static Project withStage(Project p, String stage, String engine) {
        Map<String, Project.Stage> stages = new LinkedHashMap<>(p.stages() == null ? Map.of() : p.stages());
        stages.put(stage, new Project.Stage(engine, true));
        return new Project(p.version(), p.source(), p.meta(), p.videoType(), p.speakers(), p.sttSegments(), p.rows(),
                p.ignoredSegIds(), p.glossary(), Map.copyOf(stages));
    }

    /** 구간마다 화자를 붙이고 화자표를 맞춘다(SpeakerMatching). 테스트가 직접 부른다. */
    static Project withSpeakers(Project p, SttResult stt, DiarResult diar, boolean newDiar) {
        return SpeakerMatching.withSpeakers(p, stt, diar, newDiar);
    }
}
