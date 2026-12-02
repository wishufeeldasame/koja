package koja.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.DoubleConsumer;
import koja.core.Project;
import koja.core.Project.Speaker;
import koja.core.Project.SttSegment;
import koja.core.ProjectFiles;
import koja.core.ProjectStore;
import koja.core.StageStore;
import koja.core.StageStore.DiarResult;
import koja.core.StageStore.SttResult;
import koja.core.StageStore.Turn;
import koja.runtime.ProjectLock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PipelineTest {
    @TempDir
    Path tmp;

    /** 엔진이 열리고 닫힌 순서. 동시에 두 엔진이 열려 있으면 안 된다(절대 규칙 5). */
    final List<String> log = new ArrayList<>();

    static final SttResult STT = new SttResult(1, "fake-stt", List.of(
            new SttSegment(1, 0, 1_000, "가", "ko", null),
            new SttSegment(2, 1_000, 3_000, "나", "ko", null),
            new SttSegment(3, 9_000, 9_500, "다", "ko", null)));

    // 라벨 "7"이 먼저 나오므로 S1, "3"은 S2. 구간 2는 "3"과 1.5초, "7"과 0.5초 겹친다. 구간 3은 아무 턴과도 안 겹친다.
    static final DiarResult DIAR = new DiarResult(1, "fake-diar", List.of(
            new Turn(1_500, 4_000, "3"), new Turn(0, 1_500, "7")));

    class FakeStt implements Transcriber {
        FakeStt() { log.add("open stt"); }
        public String name() { return "fake-stt"; }
        public SttResult transcribe(Path audio, DoubleConsumer progress) throws InterruptedException { progress.accept(1); return STT; }
        public void close() { log.add("close stt"); }
    }

    class FakeDiar implements Diarizer {
        FakeDiar() { log.add("open diar"); }
        public String name() { return "fake-diar"; }
        public DiarResult diarize(Path audio, DoubleConsumer progress) throws IOException { return DIAR; }
        public void close() { log.add("close diar"); }
    }

    Path newProject(List<Speaker> speakers) throws IOException {
        Path file = tmp.resolve("프로젝트 1").resolve("project.json");
        ProjectStore.save(new Project(Project.CURRENT_VERSION, new Project.Source("a.mp4", 10_000), null, null,
                speakers, List.of(), List.of(), List.of(), null, Map.of("import", new Project.Stage("ffmpeg", true))), file);
        return file;
    }

    @Test
    void runsStagesOneAtATimeAndAssignsSpeakersByOverlap() throws Exception {
        Path file = newProject(List.of());
        List<String> progress = new ArrayList<>();

        Project p = Pipeline.run(file, FakeStt::new, FakeDiar::new, (stage, f) -> progress.add(stage + " " + f));

        assertEquals(List.of("open stt", "close stt", "open diar", "close diar"), log);
        assertEquals(List.of("stt -1.0", "stt 1.0", "diar -1.0"), progress);
        assertEquals(List.of("S1", "S2"), p.sttSegments().stream().limit(2).map(SttSegment::speakerId).toList());
        assertEquals(null, p.sttSegments().get(2).speakerId());
        assertEquals(List.of(new Speaker("S1", "화자 미확인 1", false), new Speaker("S2", "화자 미확인 2", false)),
                p.speakers());
        assertTrue(p.stages().get(Pipeline.STT).done() && p.stages().get(Pipeline.DIAR).done());
        assertEquals("fake-stt", p.stages().get(Pipeline.STT).engine());
        assertEquals(p, ProjectStore.load(file));
        assertEquals(STT, StageStore.loadStt(file.resolveSibling(ProjectFiles.STT)));
    }

    @Test
    void skipsDoneStagesAndKeepsEditedSpeakerNames() throws Exception {
        Path file = newProject(List.of());
        Project first = Pipeline.run(file, FakeStt::new, FakeDiar::new, (s, f) -> {});
        ProjectStore.save(withSpeakers(first, List.of(new Speaker("S1", "선수A", true),
                new Speaker("S2", "화자 미확인 2", false))), file);
        log.clear();

        Project p = Pipeline.run(file, () -> { throw new AssertionError("STT를 다시 돌리면 안 된다"); },
                () -> { throw new AssertionError("화자 구분을 다시 돌리면 안 된다"); }, (s, f) -> {});

        assertEquals(List.of(), log);
        assertEquals(new Speaker("S1", "선수A", true), p.speakers().get(0));
    }

    /** 화자 구분을 새로 돌리면 S1이 다른 사람일 수 있다. 확정 이름을 남기면 남의 발언에 붙는다. */
    @Test
    void newDiarizationResetsSpeakerNamesForItsIds() throws Exception {
        Path file = newProject(List.of(new Speaker("S1", "선수A", true), new Speaker("S9", "선수B", true)));

        Project p = Pipeline.run(file, FakeStt::new, FakeDiar::new, (s, f) -> {});

        assertEquals(List.of(new Speaker("S1", "화자 미확인 1", false), new Speaker("S9", "선수B", true),
                new Speaker("S2", "화자 미확인 2", false)), p.speakers());
    }

    @Test
    void countsOverlappingTurnsOfOneSpeakerOnce() {
        // A: 0–3초와 1–3.5초 → 3.5초, B: 5–10초 → 5초. 겹침을 두 번 세면 A(5.5초)가 된다.
        SttResult stt = new SttResult(1, "x", List.of(new SttSegment(1, 0, 10_000, "가", "ko", null)));
        DiarResult diar = new DiarResult(1, "x", List.of(
                new Turn(0, 3_000, "A"), new Turn(1_000, 3_500, "A"), new Turn(5_000, 10_000, "B")));
        Project p = new Project(Project.CURRENT_VERSION, new Project.Source("a.mp4", 0), null, null,
                List.of(), List.of(), List.of(), List.of(), null, Map.of());

        assertEquals("S2", Pipeline.withSpeakers(p, stt, diar, true).sttSegments().get(0).speakerId());
    }

    @Test
    void prefersWordSpansOverFullSegmentWhenWordsExist() {
        // 구간 전체(0~10초)에서는 A(0~6초)가 길지만, 실제 단어(7~9.5초)는 B(6~10초) 구간에 있다.
        List<Project.Word> words = List.of(
                new Project.Word(7_000, 8_200, "안녕"),
                new Project.Word(8_000, 9_500, "하세요"));
        SttResult stt = new SttResult(1, "x", List.of(
                new SttSegment(1, 0, 10_000, "안녕하세요", "ko", null, words, null),
                // 단어가 턴과 안 겹치면 전체 구간으로 폴백한다.
                new SttSegment(2, 0, 10_000, "폴백", "ko", null, List.of(new Project.Word(11_000, 12_000, "폴백")), null)));
        DiarResult diar = new DiarResult(1, "x", List.of(
                new Turn(0, 6_000, "A"), new Turn(6_000, 10_000, "B")));
        Project p = new Project(Project.CURRENT_VERSION, new Project.Source("a.mp4", 0), null, null,
                List.of(), List.of(), List.of(), List.of(), null, Map.of());

        List<SttSegment> assigned = Pipeline.withSpeakers(p, stt, diar, true).sttSegments();
        assertEquals("S2", assigned.get(0).speakerId());
        assertEquals("S1", assigned.get(1).speakerId());
    }

    @Test
    void clampsWordSpansToParentSegmentBounds() {
        // 구간은 0~1000ms인데 마지막 단어가 950~1200ms로 구간 밖까지 뻗어도 부모 구간 안(950~1000ms, A)만 센다.
        SttResult stt = new SttResult(1, "x", List.of(
                new SttSegment(1, 0, 1_000, "끝", "ko", null,
                        List.of(new Project.Word(950, 1_200, "끝")), null)));
        DiarResult diar = new DiarResult(1, "x", List.of(
                new Turn(0, 1_000, "A"), new Turn(1_000, 2_000, "B")));
        Project p = new Project(Project.CURRENT_VERSION, new Project.Source("a.mp4", 0), null, null,
                List.of(), List.of(), List.of(), List.of(), null, Map.of());

        assertEquals("S1", Pipeline.withSpeakers(p, stt, diar, true).sttSegments().get(0).speakerId());
    }

    @Test
    void interruptBetweenStagesCancelsBeforeSaving() throws Exception {
        Path file = newProject(List.of());
        Pipeline.Opener<Transcriber> interrupting = () -> new FakeStt() {
            @Override
            public SttResult transcribe(Path audio, DoubleConsumer progress) {
                Thread.currentThread().interrupt();
                return STT;
            }
        };

        assertThrows(InterruptedException.class, () -> Pipeline.run(file, interrupting, FakeDiar::new, (s, f) -> {}));

        assertFalse(Thread.interrupted(), "interrupt 상태는 예외로 바뀌어야 한다");
        assertFalse(Files.exists(file.resolveSibling(ProjectFiles.STT)));
        assertEquals(List.of("open stt", "close stt"), log);
    }

    @Test
    void cancelWhileOpeningIsInterrupt() throws Exception {
        Path file = newProject(List.of());
        Pipeline.Opener<Transcriber> cancelled = () -> {
            Thread.currentThread().interrupt();
            throw new java.util.concurrent.CancellationException("시작 취소");
        };

        assertThrows(InterruptedException.class, () -> Pipeline.run(file, cancelled, FakeDiar::new, (s, f) -> {}));

        assertFalse(Thread.interrupted());
        assertFalse(Files.exists(file.resolveSibling(ProjectFiles.STT)));
    }

    @Test
    void rejectsNestedRunFromProgressCallback() throws Exception {
        Path file = newProject(List.of());

        assertThrows(IllegalStateException.class, () -> Pipeline.run(file, FakeStt::new, FakeDiar::new,
                (s, f) -> {
                    try {
                        Pipeline.run(file, FakeStt::new, FakeDiar::new, (s2, f2) -> {});
                    } catch (IOException | InterruptedException e) {
                        throw new AssertionError(e);
                    }
                }));
        // 첫 진행률 알림이 엔진을 열기 전이라 아무 엔진도 열리지 않는다.
        assertEquals(List.of(), log);
    }

    /** 화자 구분 done은 화자표 초기화와 같이 저장된다. 그 전에 멈추면 다음 실행이 화자 구분부터 다시 한다. */
    @Test
    void cancelledDiarizationIsNotMarkedDone() throws Exception {
        Path file = newProject(List.of(new Speaker("S1", "선수A", true)));
        Pipeline.Opener<Diarizer> interrupting = () -> new FakeDiar() {
            @Override
            public DiarResult diarize(Path audio, DoubleConsumer progress) {
                Thread.currentThread().interrupt();
                return DIAR;
            }
        };

        assertThrows(InterruptedException.class, () -> Pipeline.run(file, FakeStt::new, interrupting, (s, f) -> {}));

        Project saved = ProjectStore.load(file);
        assertTrue(saved.stages().get(Pipeline.STT).done());
        assertFalse(saved.stages().containsKey(Pipeline.DIAR));
        assertEquals(List.of(new Speaker("S1", "선수A", true)), saved.speakers());
    }

    @Test
    void buildsOneRowPerSegmentAndMarksUnknownSpeakers() throws Exception {
        Path file = newProject(List.of());

        Project p = Pipeline.run(file, FakeStt::new, FakeDiar::new, (s, f) -> {});

        assertEquals(List.of(List.of(1), List.of(2), List.of(3)), p.rows().stream().map(Project.Row::segIds).toList());
        assertEquals(List.of(0L, 1_000L, 9_000L), p.rows().stream().map(Project.Row::startMs).toList());
        assertEquals(List.of("가", "나", "다"), p.rows().stream().map(Project.Row::ko).toList());
        assertEquals(java.util.Arrays.asList("S1", "S2", null), p.rows().stream().map(Project.Row::speakerId).toList());
        // 화자 구분 직후 화자는 모두 미확인이다.
        assertTrue(p.rows().stream().allMatch(r -> r.flags().equals(List.of(Project.Flag.SPEAKER_UNSURE))));
        assertEquals(List.of(), p.ignoredSegIds());
        assertTrue(p.stages().get(Pipeline.ROWS).done());
    }

    @Test
    void keepsEditedRowsWhenNothingReran() throws Exception {
        Path file = newProject(List.of());
        Project first = Pipeline.run(file, FakeStt::new, FakeDiar::new, (s, f) -> {});
        Project.Row r = first.rows().getFirst();
        List<Project.Row> edited = new ArrayList<>(first.rows());
        edited.set(0, new Project.Row(r.id(), r.kind(), r.startMs(), r.speakerId(), "고친 말", "直した", r.segIds(), List.of()));
        ProjectStore.save(withRows(first, edited), file);

        Project p = Pipeline.run(file, () -> { throw new AssertionError("STT"); },
                () -> { throw new AssertionError("화자 구분"); }, (s, f) -> {});

        assertEquals(edited, p.rows());
    }

    /** 새 STT를 저장한 뒤 멈추면 옛 행이 새 구간 id와 어긋난다. 다음 실행이 STT는 건너뛰고 행은 다시 만들어야 한다. */
    @Test
    void cancelAfterNewSttForcesRowRebuildOnResume() throws Exception {
        Path file = newProject(List.of());
        Project first = Pipeline.run(file, FakeStt::new, FakeDiar::new, (s, f) -> {});
        ProjectStore.save(withRows(first, List.of()), file);
        Files.delete(file.resolveSibling(ProjectFiles.STT));
        Files.delete(file.resolveSibling(ProjectFiles.DIAR));
        Pipeline.Opener<Diarizer> interrupting = () -> new FakeDiar() {
            @Override
            public DiarResult diarize(Path audio, DoubleConsumer progress) {
                Thread.currentThread().interrupt();
                return DIAR;
            }
        };

        assertThrows(InterruptedException.class, () -> Pipeline.run(file, FakeStt::new, interrupting, (s, f) -> {}));
        assertFalse(ProjectStore.load(file).stages().containsKey(Pipeline.ROWS));
        log.clear();

        Project p = Pipeline.run(file, () -> { throw new AssertionError("STT를 다시 돌리면 안 된다"); },
                FakeDiar::new, (s, f) -> {});

        assertEquals(List.of("open diar", "close diar"), log);
        assertEquals(3, p.rows().size());
        assertTrue(p.stages().get(Pipeline.ROWS).done());
    }

    /** 화자 구분이 실패해도 STT 결과는 남고, 다시 돌리면 STT를 건너뛴다. */
    @Test
    void failedDiarizationKeepsSttForResume() throws Exception {
        Path file = newProject(List.of());
        Pipeline.Opener<Diarizer> failing = () -> new FakeDiar() {
            @Override
            public DiarResult diarize(Path audio, DoubleConsumer progress) throws IOException {
                throw new IOException("실패");
            }
        };

        assertThrows(IOException.class, () -> Pipeline.run(file, FakeStt::new, failing, (s, f) -> {}));
        assertEquals(List.of("open stt", "close stt", "open diar", "close diar"), log);
        assertEquals(STT, StageStore.loadStt(file.resolveSibling(ProjectFiles.STT)));
        log.clear();

        Project p = Pipeline.run(file, () -> { throw new AssertionError("STT를 다시 돌리면 안 된다"); },
                FakeDiar::new, (s, f) -> {});

        assertEquals(List.of("open diar", "close diar"), log);
        assertEquals(3, p.rows().size());
    }

    /** 결과 파일을 쓰기 전에 옛 완료 표시가 디스크에서 지워져 있어야 한다. 새 stt.json 뒤 project.json 저장 전에 멈춰도 어긋나지 않는다. */
    @Test
    void rerunClearsStageAndRowsFlagsBeforeEngineRuns() throws Exception {
        Path file = newProject(List.of());
        Pipeline.run(file, FakeStt::new, FakeDiar::new, (s, f) -> {});
        Files.delete(file.resolveSibling(ProjectFiles.STT));
        Files.delete(file.resolveSibling(ProjectFiles.DIAR));
        List<java.util.Set<String>> seen = new ArrayList<>();
        Pipeline.Opener<Transcriber> stt = () -> new FakeStt() {
            @Override
            public SttResult transcribe(Path audio, DoubleConsumer progress) throws InterruptedException {
                seen.add(load(file).stages().keySet());
                return STT;
            }
        };
        Pipeline.Opener<Diarizer> diar = () -> new FakeDiar() {
            @Override
            public DiarResult diarize(Path audio, DoubleConsumer progress) {
                seen.add(load(file).stages().keySet());
                return DIAR;
            }
        };

        Pipeline.run(file, stt, diar, (s, f) -> {});

        assertEquals(List.of(java.util.Set.of("import", Pipeline.DIAR), java.util.Set.of("import", Pipeline.STT)), seen);
    }

    static Project load(Path file) {
        try {
            return ProjectStore.load(file);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void pendingFollowsDoneFlagAndResultFile() throws Exception {
        Path file = newProject(List.of());
        Project p = Pipeline.run(file, FakeStt::new, FakeDiar::new, (s, f) -> {});
        Files.delete(file.resolveSibling(ProjectFiles.DIAR));

        assertFalse(Pipeline.pending(file, p, Pipeline.STT));
        assertTrue(Pipeline.pending(file, p, Pipeline.DIAR));
    }

    @Test
    void missingModelsOnlyForPendingStages(@TempDir Path models) {
        try (koja.runtime.ModelStore store = new koja.runtime.ModelStore(models)) {
            assertEquals(LocalEngines.DIAR_MODELS, LocalEngines.missing(store, false, true));
            assertEquals(List.of(), LocalEngines.missing(store, false, false));
        }
    }

    @Test
    void rebuildsRowsOnlyWhenAStageOrRowsArePending() throws Exception {
        Path file = newProject(List.of());
        Project p = Pipeline.run(file, FakeStt::new, FakeDiar::new, (s, f) -> {});
        assertFalse(Pipeline.rebuildsRows(file, p));

        Files.delete(file.resolveSibling(ProjectFiles.DIAR));
        assertTrue(Pipeline.rebuildsRows(file, p));
    }

    /** 작은 sherpa 모델은 설치돼 있어도 매번 확인한다(손상되면 다시 받게). 1.6GB whisper 파일은 CI에서 만들지 않는다. */
    @Test
    void ensuresPendingStageModels(@TempDir Path models) {
        try (koja.runtime.ModelStore store = new koja.runtime.ModelStore(models)) {
            assertEquals(LocalEngines.STT_MODELS, LocalEngines.toEnsure(store, true, false));
            assertEquals(LocalEngines.DIAR_MODELS, LocalEngines.toEnsure(store, false, true));
        }
    }

    static Project withRows(Project p, List<Project.Row> rows) {
        return new Project(p.version(), p.source(), p.meta(), p.videoType(), p.speakers(), p.sttSegments(), rows,
                p.ignoredSegIds(), p.glossary(), p.stages());
    }

    static Project withSpeakers(Project p, List<Speaker> speakers) {
        return new Project(p.version(), p.source(), p.meta(), p.videoType(), speakers, p.sttSegments(), p.rows(),
                p.ignoredSegIds(), p.glossary(), p.stages());
    }

    @Test
    void failedStageClosesEngineAndLeavesNoResult() throws Exception {
        Path file = newProject(List.of());
        Pipeline.Opener<Transcriber> failing = () -> new FakeStt() {
            @Override
            public SttResult transcribe(Path audio, DoubleConsumer progress) throws InterruptedException {
                throw new InterruptedException("취소");
            }
        };

        assertThrows(InterruptedException.class, () -> Pipeline.run(file, failing, FakeDiar::new, (s, f) -> {}));

        assertEquals(List.of("open stt", "close stt"), log);
        assertFalse(Files.exists(file.resolveSibling(ProjectFiles.STT)));
        assertFalse(ProjectStore.load(file).stages().containsKey(Pipeline.STT));
    }

    LlmClient fakeLlm() {
        log.add("open llm");
        StructurerTest.FakeLlm llm = new StructurerTest.FakeLlm() {
            @Override
            public void close() {
                log.add("close llm");
            }
        };
        llm.analysis = "{\"videoType\":\"INTERVIEW_JA\",\"speakers\":[{\"id\":\"S1\",\"role\":\"INTERVIEWEE\"},"
                + "{\"id\":\"S2\",\"role\":\"INTERVIEWER_JA\"},{\"id\":\"?\",\"role\":\"UNKNOWN\"}]}";
        llm.chunk = ids -> StructurerTest.items(ids, "LINE", true).replace("{\"id\":3,\"action\":\"LINE\"",
                "{\"id\":3,\"action\":\"IGNORE\"");
        return llm;
    }

    /** 번역 요청에도 답하는 구조화 LLM(같은 모델로 5·7단계). */
    LlmClient fakeSharedLlm() {
        StructurerTest.FakeLlm structuring = (StructurerTest.FakeLlm) fakeLlm();
        return new LlmClient() {
            public String name() { return structuring.name(); }
            public Response complete(Request request) throws IOException {
                return request.jsonSchema().contains("\"ja\"")
                        ? new Response(TranslatorTest.reply(TranslatorTest.ids(request)), null, "stop")
                        : structuring.complete(request);
            }
            public void close() { structuring.close(); }
        };
    }

    LlmClient fakeMt() {
        log.add("open mt");
        return new TranslatorTest.FakeLlm() {
            @Override
            public void close() { log.add("close mt"); }
        };
    }

    static final Pipeline.Opener<LlmClient> NO_LLM = () -> { throw new AssertionError("LLM"); };

    @Test
    void sameModelKeepsOneLlmOpenForStructuringAndTranslation() throws Exception {
        Path file = newProject(List.of());
        Pipeline.Opener<LlmClient> shared = this::fakeSharedLlm;
        List<String> stages = new ArrayList<>();

        Project p = Pipeline.run(file, FakeStt::new, FakeDiar::new, shared, shared, null, (s, f) -> stages.add(s));

        assertEquals(List.of("open stt", "close stt", "open diar", "close diar", "open llm", "close llm"), log);
        assertTrue(stages.contains(Pipeline.TRANSLATE));
        assertEquals(List.of("訳r1", "訳r2"), p.rows().stream().map(Project.Row::ja).toList());
        assertEquals(List.of("가", "나"), p.rows().stream().map(Project.Row::ko).toList());
        assertEquals("fake-llm", p.stages().get(Pipeline.TRANSLATE).engine());
        StageStore.TranslationResult t = StageStore.loadTranslation(file.resolveSibling(ProjectFiles.TRANSLATION));
        assertEquals(List.of(new StageStore.RowJa("r1", "訳r1"), new StageStore.RowJa("r2", "訳r2")), t.rows());
        assertEquals(p, ProjectStore.load(file));
        assertFalse(Pipeline.pending(file, p, Pipeline.TRANSLATE));

        Project again = Pipeline.run(file, () -> { throw new AssertionError("STT"); },
                () -> { throw new AssertionError("화자 구분"); }, NO_LLM, NO_LLM, null, (s, f) -> {});
        assertEquals(p, again);
    }

    @Test
    void otherModelClosesStructuringBeforeOpeningTranslator() throws Exception {
        Path file = newProject(List.of());

        Project p = Pipeline.run(file, FakeStt::new, FakeDiar::new, this::fakeLlm, this::fakeMt, null, (s, f) -> {});

        assertEquals(List.of("open stt", "close stt", "open diar", "close diar", "open llm", "close llm", "open mt",
                "close mt"), log);
        assertEquals("fake-mt", p.stages().get(Pipeline.TRANSLATE).engine());
    }

    @Test
    void translationAloneOpensOnlyTranslator() throws Exception {
        Path file = newProject(List.of());
        Project structured = Pipeline.run(file, FakeStt::new, FakeDiar::new, this::fakeLlm, (s, f) -> {});
        assertTrue(Pipeline.pending(file, structured, Pipeline.TRANSLATE));
        log.clear();

        Project p = Pipeline.run(file, () -> { throw new AssertionError("STT"); },
                () -> { throw new AssertionError("화자 구분"); }, NO_LLM, this::fakeMt, null, (s, f) -> {});

        assertEquals(List.of("open mt", "close mt"), log);
        assertEquals(List.of("訳r1", "訳r2"), p.rows().stream().map(Project.Row::ja).toList());
    }

    @Test
    void rebuildingRowsClearsTranslationDone() throws Exception {
        Path file = newProject(List.of());
        Pipeline.Opener<LlmClient> shared = this::fakeSharedLlm;
        Pipeline.run(file, FakeStt::new, FakeDiar::new, shared, shared, null, (s, f) -> {});
        Files.delete(file.resolveSibling(ProjectFiles.ROWS));

        Project p = Pipeline.run(file, FakeStt::new, FakeDiar::new, this::fakeLlm, (s, f) -> {});

        assertFalse(p.stages().containsKey(Pipeline.TRANSLATE));
        assertEquals(Arrays.asList(null, null), p.rows().stream().map(Project.Row::ja).toList());
    }

    @Test
    void rerunningTranslationClearsOldDoneBeforeAskingAndRowRebuildMakesItPending() throws Exception {
        Path file = newProject(List.of());
        Pipeline.Opener<LlmClient> shared = this::fakeSharedLlm;
        Project p = Pipeline.run(file, FakeStt::new, FakeDiar::new, shared, shared, null, (s, f) -> {});
        // r2 번역을 비우고 translation.json을 지우면 번역만 다시 돈다.
        List<Project.Row> rows = new ArrayList<>(p.rows());
        Project.Row r2 = rows.get(1);
        rows.set(1, new Project.Row(r2.id(), r2.kind(), r2.startMs(), r2.speakerId(), r2.ko(), null, r2.segIds(), r2.flags()));
        ProjectStore.save(withRows(p, rows), file);
        Files.delete(file.resolveSibling(ProjectFiles.TRANSLATION));
        List<Boolean> doneWhileAsking = new ArrayList<>();
        Pipeline.Opener<LlmClient> mt = () -> new TranslatorTest.FakeLlm() {
            @Override
            public Response complete(Request request) throws IOException {
                doneWhileAsking.add(ProjectStore.load(file).stages().containsKey(Pipeline.TRANSLATE));
                return super.complete(request);
            }
        };

        Project again = Pipeline.run(file, FakeStt::new, FakeDiar::new, NO_LLM, mt, null, (s, f) -> {});

        assertEquals(List.of(false), doneWhileAsking);
        assertEquals(List.of("訳r1", "訳r2"), again.rows().stream().map(Project.Row::ja).toList());
        assertFalse(Pipeline.pending(file, again, Pipeline.TRANSLATE));
        Files.delete(file.resolveSibling(ProjectFiles.ROWS));
        assertTrue(Pipeline.pending(file, again, Pipeline.TRANSLATE));
    }

    @Test
    void missingGlossaryFailsBeforeOpeningTranslatorAndKeepsRows() throws Exception {
        Path file = newProject(List.of());
        Project p0 = ProjectStore.load(file);
        ProjectStore.save(new Project(p0.version(), p0.source(), p0.meta(), p0.videoType(), p0.speakers(),
                p0.sttSegments(), p0.rows(), p0.ignoredSegIds(), "none", p0.stages()), file);

        assertThrows(IOException.class, () -> Pipeline.run(file, FakeStt::new, FakeDiar::new, this::fakeLlm,
                this::fakeMt, tmp.resolve("용어집"), (s, f) -> {}));

        assertFalse(log.contains("open mt"));
        Project saved = ProjectStore.load(file);
        assertTrue(saved.stages().get(Pipeline.ROWS).done());
        assertEquals(2, saved.rows().size());
        assertFalse(saved.stages().containsKey(Pipeline.TRANSLATE));
    }

    @Test
    void structuresRowsWithLlmAfterOtherEnginesClosed() throws Exception {
        Path file = newProject(List.of());

        Project p = Pipeline.run(file, FakeStt::new, FakeDiar::new, this::fakeLlm, (s, f) -> {});

        assertEquals(List.of("open stt", "close stt", "open diar", "close diar", "open llm", "close llm"), log);
        assertEquals(List.of(List.of(1), List.of(2)), p.rows().stream().map(Project.Row::segIds).toList());
        assertEquals(List.of(3), p.ignoredSegIds());
        // 자동 판별 유형은 rows.json에만 둔다(사용자 지정값과 구분).
        assertNull(p.videoType());
        assertEquals("fake-llm", p.stages().get(Pipeline.ROWS).engine());
        StageStore.RowsResult rows = StageStore.loadRows(file.resolveSibling(ProjectFiles.ROWS));
        assertEquals(List.of(3), rows.ignoredUnitIds());
        assertEquals(Project.VideoType.INTERVIEW_JA, rows.videoType());
        assertEquals(p, ProjectStore.load(file));

        Project again = Pipeline.run(file, () -> { throw new AssertionError("STT"); },
                () -> { throw new AssertionError("화자 구분"); }, () -> { throw new AssertionError("LLM"); }, (s, f) -> {});
        assertEquals(p, again);
    }

    @Test
    void failedStructuringKeepsDiarizationDoneForResume() throws Exception {
        Path file = newProject(List.of());

        assertThrows(IOException.class, () -> Pipeline.run(file, FakeStt::new, FakeDiar::new,
                () -> { throw new IOException("서버 시작 실패"); }, (s, f) -> {}));

        Project saved = ProjectStore.load(file);
        assertTrue(saved.stages().get(Pipeline.DIAR).done());
        assertFalse(saved.stages().containsKey(Pipeline.ROWS));
        assertEquals(2, saved.speakers().size());
        assertEquals(List.of(), saved.rows());
    }

    @Test
    void missingRowsJsonMakesStructuredRowsPending() throws Exception {
        Path file = newProject(List.of());
        Project p = Pipeline.run(file, FakeStt::new, FakeDiar::new, this::fakeLlm, (s, f) -> {});
        assertFalse(Pipeline.rebuildsRows(file, p));

        Files.delete(file.resolveSibling(ProjectFiles.ROWS));

        assertTrue(Pipeline.rebuildsRows(file, p));
    }

    @Test
    void settingsGlossaryOverridesProjectGlossaryAndRecordsBothFiles() throws Exception {
        Path file = newProject(List.of());
        Project p0 = ProjectStore.load(file);
        ProjectStore.save(new Project(p0.version(), p0.source(), p0.meta(), p0.videoType(), p0.speakers(),
                p0.sttSegments(), p0.rows(), p0.ignoredSegIds(), "valorant", p0.stages()), file);
        Path glossaryDir = tmp.resolve("사용자 용어집");
        Files.createDirectories(glossaryDir);
        Files.writeString(glossaryDir.resolve("custom-game.json"),
                "{\"version\":1,\"id\":\"custom-game\",\"name\":\"Custom\",\"terms\":[{\"ko\":\"가\",\"ja\":\"ガ\"}]}",
                StandardCharsets.UTF_8);

        List<String> prompts = new ArrayList<>();
        Pipeline.Opener<LlmClient> shared = () -> {
            LlmClient base = fakeSharedLlm();
            return new LlmClient() {
                public String name() { return base.name(); }
                public Response complete(Request request) throws IOException, InterruptedException {
                    if (request.jsonSchema().contains("\"ja\"")) {
                        prompts.add(request.messages().stream().map(Message::content).reduce("", (a, b) -> a + "\n" + b));
                    }
                    return base.complete(request);
                }
                public void close() throws IOException { base.close(); }
            };
        };

        Project p = Pipeline.run(file, FakeStt::new, FakeDiar::new, shared, shared, "custom-game", glossaryDir, (s, f) -> {});

        assertEquals(List.of("open stt", "close stt", "open diar", "close diar", "open llm", "close llm"), log);
        assertEquals("custom-game", p.glossary());
        assertEquals("custom-game", ProjectStore.load(file).glossary());
        StageStore.TranslationResult t = StageStore.loadTranslation(file.resolveSibling(ProjectFiles.TRANSLATION));
        assertEquals("custom-game", t.glossary());
        assertTrue(prompts.stream().anyMatch(text -> text.contains("가") && text.contains("ガ")));
    }

    @Test
    void blankSettingsGlossaryDisablesGlossaryAndSkippedTranslationKeepsExistingGlossary() throws Exception {
        Path file = newProject(List.of());
        Project p0 = ProjectStore.load(file);
        ProjectStore.save(new Project(p0.version(), p0.source(), p0.meta(), p0.videoType(), p0.speakers(),
                p0.sttSegments(), p0.rows(), p0.ignoredSegIds(), "valorant", p0.stages()), file);
        Pipeline.Opener<LlmClient> shared = this::fakeSharedLlm;

        Project translated = Pipeline.run(file, FakeStt::new, FakeDiar::new, shared, shared, "", tmp.resolve("용어집"),
                (s, f) -> {});

        assertNull(translated.glossary());
        assertNull(StageStore.loadTranslation(file.resolveSibling(ProjectFiles.TRANSLATION)).glossary());

        // 번역이 이미 완료됐으면 다른 설정 용어집으로 다시 실행해도 번역과 기존 project.glossary를 건드리지 않는다.
        ProjectStore.save(new Project(translated.version(), translated.source(), translated.meta(), translated.videoType(),
                translated.speakers(), translated.sttSegments(), translated.rows(), translated.ignoredSegIds(),
                "valorant", translated.stages()), file);
        log.clear();

        Project skipped = Pipeline.run(file, () -> { throw new AssertionError("STT"); },
                () -> { throw new AssertionError("화자 구분"); }, NO_LLM, NO_LLM, "", tmp.resolve("용어집"), (s, f) -> {});

        assertEquals(List.of(), log);
        assertEquals("valorant", skipped.glossary());
    }

    @Test
    void cancelledTranslationClosesSharedLlmKeepsStructuredRowsAndResumes() throws Exception {
        Path file = newProject(List.of());
        Pipeline.Opener<LlmClient> cancelling = () -> {
            LlmClient base = fakeSharedLlm();
            return new LlmClient() {
                public String name() { return base.name(); }
                public Response complete(Request request) throws IOException, InterruptedException {
                    if (request.jsonSchema().contains("\"ja\"")) {
                        throw new InterruptedException("번역 취소");
                    }
                    return base.complete(request);
                }
                public void close() throws IOException { base.close(); }
            };
        };

        assertThrows(InterruptedException.class,
                () -> Pipeline.run(file, FakeStt::new, FakeDiar::new, cancelling, cancelling, "valorant", null, (s, f) -> {}));

        assertEquals(List.of("open stt", "close stt", "open diar", "close diar", "open llm", "close llm"), log);
        Project saved = ProjectStore.load(file);
        assertTrue(saved.stages().get(Pipeline.ROWS).done());
        assertFalse(saved.stages().containsKey(Pipeline.TRANSLATE));
        assertFalse(Files.exists(file.resolveSibling(ProjectFiles.TRANSLATION)));
        assertEquals(Arrays.asList(null, null), saved.rows().stream().map(Project.Row::ja).toList());
        assertFalse(Pipeline.rebuildsRows(file, saved));
        assertTrue(Pipeline.pending(file, saved, Pipeline.TRANSLATE));

        log.clear();
        Pipeline.Opener<LlmClient> resumeLlm = this::fakeSharedLlm;
        Project resumed = Pipeline.run(file, () -> { throw new AssertionError("STT"); },
                () -> { throw new AssertionError("화자 구분"); }, resumeLlm, resumeLlm, "valorant", null, (s, f) -> {});

        assertEquals(List.of("open llm", "close llm"), log);
        assertEquals(List.of("訳r1", "訳r2"), resumed.rows().stream().map(Project.Row::ja).toList());
        assertTrue(resumed.stages().get(Pipeline.TRANSLATE).done());
        assertEquals("valorant", resumed.glossary());
    }

    @Test
    void invalidSettingsGlossaryClosesSharedStructuringLlmAndKeepsRows() throws Exception {
        Path file = newProject(List.of());
        Pipeline.Opener<LlmClient> shared = this::fakeSharedLlm;

        assertThrows(IOException.class, () -> Pipeline.run(file, FakeStt::new, FakeDiar::new, shared, shared,
                "missing-glossary", tmp.resolve("용어집"), (s, f) -> {}));

        assertEquals(List.of("open stt", "close stt", "open diar", "close diar", "open llm", "close llm"), log);
        Project saved = ProjectStore.load(file);
        assertTrue(saved.stages().get(Pipeline.ROWS).done());
        assertEquals(2, saved.rows().size());
        assertFalse(saved.stages().containsKey(Pipeline.TRANSLATE));
    }

    @Test
    void zeroTranslatableRowsSkipsOpeningLlmAndRecordsSettingsGlossary() throws Exception {
        Path file = newProject(List.of());
        Project structured = Pipeline.run(file, FakeStt::new, FakeDiar::new, this::fakeLlm, (s, f) -> {});
        List<Project.Row> alreadyDone = List.of(
                new Project.Row("r1", Project.RowKind.QUESTION_JA, null, null, null, "質問ですか", List.of(1), List.of()),
                new Project.Row("r2", Project.RowKind.LINE, 1_000L, "S2", "나", "すでに翻訳済み", List.of(2), List.of()));
        ProjectStore.save(withRows(structured, alreadyDone), file);
        log.clear();

        Project p = Pipeline.run(file, () -> { throw new AssertionError("STT"); },
                () -> { throw new AssertionError("화자 구분"); }, NO_LLM, NO_LLM, "valorant", null, (s, f) -> {});

        assertEquals(List.of(), log);
        assertEquals(Pipeline.EMPTY_TRANSLATE_ENGINE, p.stages().get(Pipeline.TRANSLATE).engine());
        assertEquals("valorant", p.glossary());
        StageStore.TranslationResult t = StageStore.loadTranslation(file.resolveSibling(ProjectFiles.TRANSLATION));
        assertEquals("valorant", t.glossary());
        assertEquals(List.of(), t.rows());
    }

    @Test
    void externalReviewSaveDuringTranslationRaisesConflictWithoutOverwriting() throws Exception {
        Path file = newProject(List.of());
        Project structured = Pipeline.run(file, FakeStt::new, FakeDiar::new, this::fakeLlm, (s, f) -> {});
        ProjectStore.Loaded windowB = ProjectStore.loadWithStamp(file);
        log.clear();

        // 창 A가 번역만 이어 실행하는 도중 창 B가 일본어 셀과 한국어를 수정해 저장한다.
        Pipeline.Opener<LlmClient> racingMt = () -> {
            LlmClient base = fakeSharedLlm();
            return new LlmClient() {
                public String name() { return base.name(); }
                public Response complete(Request request) throws IOException, InterruptedException {
                    List<Project.Row> rows = new ArrayList<>(windowB.project().rows());
                    Project.Row r0 = rows.get(0);
                    Project.Row r1 = rows.get(1);
                    rows.set(0, new Project.Row(r0.id(), r0.kind(), r0.startMs(), r0.speakerId(), r0.ko(), "手動翻訳",
                            r0.segIds(), List.of()));
                    rows.set(1, new Project.Row(r1.id(), r1.kind(), r1.startMs(), r1.speakerId(), "고친 나", r1.ja(),
                            r1.segIds(), r1.flags()));
                    try (ProjectLock ignored = ProjectLock.acquire(file)) {
                        ProjectStore.saveIfUnchanged(withRows(windowB.project(), rows), file, windowB.sha256());
                    }
                    return base.complete(request);
                }
                public void close() throws IOException { base.close(); }
            };
        };

        assertThrows(ProjectStore.ConflictException.class, () -> Pipeline.run(file,
                () -> { throw new AssertionError("STT"); },
                () -> { throw new AssertionError("화자 구분"); },
                racingMt, racingMt, "valorant", null, (s, f) -> {}));

        // LLM은 정상 종료되고, 창 B의 검수 저장이 덮이지 않았으며 translation.json·완료 표시도 남지 않는다.
        assertEquals(List.of("open llm", "close llm"), log);
        Project onDisk = ProjectStore.load(file);
        assertEquals("手動翻訳", onDisk.rows().get(0).ja());
        assertEquals("고친 나", onDisk.rows().get(1).ko());
        assertNull(onDisk.rows().get(1).ja());
        assertFalse(onDisk.stages().containsKey(Pipeline.TRANSLATE));
        assertFalse(Files.exists(file.resolveSibling(ProjectFiles.TRANSLATION)));
        assertTrue(onDisk.stages().get(Pipeline.ROWS).done());
        assertEquals(structured.rows().size(), onDisk.rows().size());
    }

    @Test
    void staleReviewSaveAfterTranslationRaisesConflictWithoutOverwriting() throws Exception {
        Path file = newProject(List.of());
        Pipeline.run(file, FakeStt::new, FakeDiar::new, this::fakeLlm, (s, f) -> {});
        ProjectStore.Loaded windowB = ProjectStore.loadWithStamp(file);
        log.clear();

        // 창 A가 번역을 끝내고 저장한 뒤, 옛 스냅샷을 든 창 B가 저장하려 하면 충돌로 막힌다.
        Pipeline.Opener<LlmClient> shared = this::fakeSharedLlm;
        Project translated = Pipeline.run(file,
                () -> { throw new AssertionError("STT"); },
                () -> { throw new AssertionError("화자 구분"); },
                shared, shared, "valorant", null, (s, f) -> {});
        assertEquals(List.of("訳r1", "訳r2"), translated.rows().stream().map(Project.Row::ja).toList());

        List<Project.Row> staleEdit = new ArrayList<>(windowB.project().rows());
        Project.Row r0 = staleEdit.get(0);
        staleEdit.set(0, new Project.Row(r0.id(), r0.kind(), r0.startMs(), r0.speakerId(), r0.ko(), "古い編集",
                r0.segIds(), r0.flags()));

        assertThrows(ProjectStore.ConflictException.class, () -> {
            try (ProjectLock ignored = ProjectLock.acquire(file)) {
                ProjectStore.saveIfUnchanged(withRows(windowB.project(), staleEdit), file, windowB.sha256());
            }
        });

        Project onDisk = ProjectStore.load(file);
        assertEquals(List.of("訳r1", "訳r2"), onDisk.rows().stream().map(Project.Row::ja).toList());
        assertTrue(onDisk.stages().get(Pipeline.TRANSLATE).done());
    }

    @Test
    void expectedStampMismatchAbortsBeforeRebuildingRowsOrOpeningEngines() throws Exception {
        Path file = newProject(List.of());
        Pipeline.run(file, FakeStt::new, FakeDiar::new, this::fakeLlm, (s, f) -> {});
        Files.delete(file.resolveSibling(ProjectFiles.ROWS));
        ProjectStore.Loaded approved = ProjectStore.loadWithStamp(file);
        log.clear();

        // 승인 뒤 다른 창이 일본어 셀을 채워 저장한다.
        List<Project.Row> edited = new ArrayList<>(approved.project().rows());
        Project.Row r0 = edited.get(0);
        edited.set(0, new Project.Row(r0.id(), r0.kind(), r0.startMs(), r0.speakerId(), r0.ko(), "承認後の編集",
                r0.segIds(), r0.flags()));
        try (ProjectLock ignored = ProjectLock.acquire(file)) {
            ProjectStore.saveIfUnchanged(withRows(approved.project(), edited), file, approved.sha256());
        }

        assertThrows(ProjectStore.ConflictException.class, () -> Pipeline.run(file,
                FakeStt::new, FakeDiar::new, this::fakeSharedLlm, this::fakeSharedLlm,
                "valorant", null, approved.sha256(), (s, f) -> {}));

        assertEquals(List.of(), log);
        assertEquals("承認後の編集", ProjectStore.load(file).rows().get(0).ja());
        assertFalse(Files.exists(file.resolveSibling(ProjectFiles.ROWS)));
    }
}
