package koja.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.DoubleConsumer;
import koja.core.Glossary;
import koja.core.Project;
import koja.core.Project.Row;
import koja.core.Project.RowKind;
import koja.core.Project.SttSegment;
import koja.core.ProjectFiles;
import koja.core.ProjectStore;
import koja.core.StageStore;
import koja.core.StageStore.DiarResult;
import koja.core.StageStore.RowsResult;
import koja.core.StageStore.SttResult;
import koja.core.StageStore.Turn;
import koja.engine.Diarizer;
import koja.engine.LlamaModel;
import koja.engine.LlmClient;
import koja.engine.Pipeline;
import koja.engine.Transcriber;
import koja.runtime.AppSettings;
import koja.runtime.AppSettings.StageEngines;
import koja.runtime.ModelStore;
import koja.runtime.ModelStore.ModelSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PipelineDialogTest {
    @TempDir
    Path tmp;

    @Test
    void resolvesSelectedLlamaModelAndFallsBackToDefault() {
        AppSettings e4b = new AppSettings(LlamaModel.GEMMA_4_E4B.id(), "valorant", StageEngines.allLocal());
        AppSettings b26 = new AppSettings(LlamaModel.GEMMA_4_26B.id(), "valorant", StageEngines.allLocal());
        AppSettings unknown = new AppSettings("unknown-model", "valorant", StageEngines.allLocal());

        assertEquals(LlamaModel.GEMMA_4_E4B, SettingsDialog.resolveModel(e4b));
        assertEquals(LlamaModel.GEMMA_4_26B, SettingsDialog.resolveModel(b26));
        assertEquals(LlamaModel.DEFAULT, SettingsDialog.resolveModel(unknown));
        assertEquals(LlamaModel.DEFAULT, SettingsDialog.resolveModel(null));
    }

    @Test
    void decidesWhenLlmIsNeededIncludingResumeAfterSttWithEmptyProjectSegments() throws IOException {
        Path projectFile = tmp.resolve(ProjectFiles.PROJECT);
        Path sttFile = tmp.resolve(ProjectFiles.STT);
        Project emptySegments = new Project(
                Project.CURRENT_VERSION,
                new Project.Source("a.mp4", 1_000),
                new Project.Meta("t", "", List.of()),
                null, List.of(), List.of(), List.of(), List.of(), null, Map.of());
        Project withSegments = new Project(
                Project.CURRENT_VERSION,
                new Project.Source("a.mp4", 1_000),
                new Project.Meta("t", "", List.of()),
                null, List.of(),
                List.of(new SttSegment(1, 0, 500, "안녕", "ko", null)),
                List.of(), List.of(), null, Map.of());

        assertTrue(PipelineDialog.needsLlm(true, true, true, projectFile, emptySegments));
        assertTrue(PipelineDialog.needsLlm(true, true, false, projectFile, withSegments));
        assertFalse(PipelineDialog.needsLlm(false, false, false, projectFile, withSegments));

        // STT 완료 후 화자 구분 중 취소하면 project.sttSegments는 비어 있지만 stt.json에 발언이 있다.
        StageStore.saveStt(new SttResult(StageStore.CURRENT_VERSION, "whisper",
                List.of(new SttSegment(1, 0, 500, "안녕", "ko", null))), sttFile);
        assertTrue(PipelineDialog.needsLlm(true, true, false, projectFile, emptySegments));

        // stt.json 자체에 발언이 0개일 때만 LLM을 건너뛴다.
        StageStore.saveStt(new SttResult(StageStore.CURRENT_VERSION, "whisper", List.of()), sttFile);
        assertFalse(PipelineDialog.needsLlm(true, true, false, projectFile, emptySegments));
    }

    @Test
    void decidesWhenLlmIsNeededForTranslationOnlyResume() {
        Path projectFile = tmp.resolve(ProjectFiles.PROJECT);
        Project needsLineJa = projectWithRows(List.of(
                new Row("r1", RowKind.LINE, 0L, "S1", "안녕", null, List.of(1), List.of())));
        Project needsQuestionKoNbspJa = projectWithRows(List.of(
                new Row("r1", RowKind.QUESTION_KO, 0L, "S1", "질문", "\u00A0", List.of(1), List.of())));
        Project questionJaOnly = projectWithRows(List.of(
                new Row("r1", RowKind.QUESTION_JA, null, null, null, "質問", List.of(1), List.of())));
        Project alreadyTranslated = projectWithRows(List.of(
                new Row("r1", RowKind.LINE, 0L, "S1", "안녕", "こんにちは", List.of(1), List.of())));
        Project blankKoOnly = projectWithRows(List.of(
                new Row("r1", RowKind.LINE, 0L, "S1", "   ", null, List.of(1), List.of())));

        assertTrue(PipelineDialog.needsLlm(false, true, false, projectFile, needsLineJa));
        assertTrue(PipelineDialog.needsLlm(false, true, false, projectFile, needsQuestionKoNbspJa));
        assertFalse(PipelineDialog.needsLlm(false, true, false, projectFile, questionJaOnly));
        assertFalse(PipelineDialog.needsLlm(false, true, false, projectFile, alreadyTranslated));
        assertFalse(PipelineDialog.needsLlm(false, true, false, projectFile, blankKoOnly));
        assertFalse(PipelineDialog.needsLlm(false, false, false, projectFile, needsLineJa));
    }

    @Test
    void resolvesAndValidatesGlossaryFromSettings() throws IOException {
        assertEquals("valorant", PipelineDialog.resolveGlossaryId(AppSettings.defaults()));
        assertEquals("valorant", PipelineDialog.resolveGlossaryId(null));
        assertNull(PipelineDialog.resolveGlossaryId(new AppSettings("gemma-4-e4b", "", StageEngines.allLocal())));
        assertNull(PipelineDialog.resolveGlossaryId(new AppSettings("gemma-4-e4b", "   ", StageEngines.allLocal())));
        assertEquals("custom-game",
                PipelineDialog.resolveGlossaryId(new AppSettings("gemma-4-e4b", " custom-game ", StageEngines.allLocal())));

        assertEquals(Glossary.EMPTY, PipelineDialog.validateGlossary(null, tmp.resolve("없는 폴더")));
        assertEquals("valorant", PipelineDialog.validateGlossary("valorant", tmp.resolve("없는 폴더")).id());

        Path customDir = tmp.resolve("사용자 용어집");
        Files.createDirectories(customDir);
        Files.writeString(customDir.resolve("custom-game.json"),
                "{\"version\":1,\"id\":\"custom-game\",\"name\":\"Custom\",\"terms\":[{\"ko\":\"교전\",\"ja\":\"交戦\"}]}",
                StandardCharsets.UTF_8);
        Glossary custom = PipelineDialog.validateGlossary("custom-game", customDir);
        assertEquals("custom-game", custom.id());
        assertEquals(1, custom.terms().size());

        assertThrows(IOException.class, () -> PipelineDialog.validateGlossary("missing-game", customDir));

        Files.writeString(customDir.resolve("valorant.json"), "{corrupt", StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> PipelineDialog.validateGlossary("valorant", customDir));
    }

    @Test
    void detectsSavedReviewStateWhenAllRowsAreHidden() {
        Project empty = new Project(
                Project.CURRENT_VERSION,
                new Project.Source("a.mp4", 1_000),
                new Project.Meta("t", "", List.of()),
                null, List.of(), List.of(), List.of(), List.of(), null, Map.of());
        Project allHidden = new Project(
                Project.CURRENT_VERSION,
                new Project.Source("a.mp4", 1_000),
                new Project.Meta("t", "", List.of()),
                null, List.of(), List.of(), List.of(), List.of(1, 2), null, Map.of());

        assertFalse(PipelineDialog.hasSavedReviewState(empty));
        assertTrue(PipelineDialog.hasSavedReviewState(allHidden));
    }

    @Test
    void includesSelectedLlmModelInMissingAndEnsureListsWhenNeeded() {
        try (ModelStore store = new ModelStore(tmp)) {
            List<ModelSpec> missing26b = PipelineDialog.missingModels(
                    store, false, false, true, LlamaModel.GEMMA_4_26B);
            assertEquals(List.of(LlamaModel.GEMMA_4_26B.spec()), missing26b);

            List<ModelSpec> ensure26b = PipelineDialog.modelsToEnsure(
                    store, false, false, true, LlamaModel.GEMMA_4_26B);
            assertEquals(List.of(LlamaModel.GEMMA_4_26B.spec()), ensure26b);

            List<ModelSpec> noLlm = PipelineDialog.missingModels(
                    store, false, false, false, LlamaModel.GEMMA_4_26B);
            assertEquals(List.of(), noLlm);
        }
    }

    @Test
    void openLlmFailsWithoutDownloadingWhenModelFileDisappeared() {
        try (ModelStore store = new ModelStore(tmp)) {
            IOException ex = assertThrows(IOException.class,
                    () -> PipelineDialog.openLlm(store, LlamaModel.GEMMA_4_E4B).open());
            assertTrue(ex.getMessage().contains("LLM 모델 파일이 없습니다"), ex.getMessage());
        }
    }

    @Test
    void detectsCorruptedAndMismatchedRowsJsonForRecovery() throws Exception {
        Path projectFile = tmp.resolve(ProjectFiles.PROJECT);
        Path rowsFile = tmp.resolve(ProjectFiles.ROWS);
        Project structured = new Project(
                Project.CURRENT_VERSION,
                new Project.Source("a.mp4", 1_000),
                new Project.Meta("t", "", List.of()),
                null, List.of(), List.of(), List.of(), List.of(), null,
                Map.of(Pipeline.ROWS, new Project.Stage("llama-server/gemma-4-e4b", true)));

        assertEquals(PipelineDialog.RowsFileState.OK, PipelineDialog.inspectRowsFile(projectFile, structured).state());
        ProjectStore.save(structured, projectFile);

        Files.writeString(rowsFile, "{corrupt", StandardCharsets.UTF_8);
        assertEquals(PipelineDialog.RowsFileState.CORRUPT, PipelineDialog.inspectRowsFile(projectFile, structured).state());
        assertTrue(PipelineDialog.deleteInvalidRowsIfStillNeeded(projectFile));
        assertFalse(Files.exists(rowsFile));

        // 다른 엔진의 정상 rows.json은 불일치(MISMATCH)로 감지하고 확인 후 교체할 수 있다.
        StageStore.saveRows(new RowsResult(StageStore.CURRENT_VERSION, "llama-server/gemma-4-26b-a4b",
                Project.VideoType.FREE, Map.of(), List.of(), List.of(), List.of()), rowsFile);
        assertEquals(PipelineDialog.RowsFileState.MISMATCH, PipelineDialog.inspectRowsFile(projectFile, structured).state());

        // 다른 창이 일치하는 정상 rows.json으로 바꾼 뒤에는 잠금 안 재확인에서 삭제하지 않는다.
        StageStore.saveRows(new RowsResult(StageStore.CURRENT_VERSION, "llama-server/gemma-4-e4b",
                Project.VideoType.FREE, Map.of(), List.of(), List.of(), List.of()), rowsFile);
        assertEquals(PipelineDialog.RowsFileState.OK, PipelineDialog.inspectRowsFile(projectFile, structured).state());
        assertFalse(PipelineDialog.deleteInvalidRowsIfStillNeeded(projectFile));
        assertTrue(Files.exists(rowsFile));
    }

    @Test
    void formatsStageLabelsIncludingStructuringAndTranslation() {
        assertEquals("음성 인식(STT)", PipelineDialog.label(Pipeline.STT, LlamaModel.GEMMA_4_E4B));
        assertEquals("화자 구분", PipelineDialog.label(Pipeline.DIAR, LlamaModel.GEMMA_4_E4B));
        assertTrue(PipelineDialog.label(Pipeline.ROWS, LlamaModel.GEMMA_4_E4B).startsWith("구조화"));
        assertTrue(PipelineDialog.label(Pipeline.ROWS, LlamaModel.GEMMA_4_26B).contains("26B"));
        assertEquals("구조화", PipelineDialog.label(Pipeline.ROWS, null));
        assertTrue(PipelineDialog.label(Pipeline.TRANSLATE, LlamaModel.GEMMA_4_E4B).startsWith("번역"));
        assertTrue(PipelineDialog.label(Pipeline.TRANSLATE, LlamaModel.GEMMA_4_26B).contains("26B"));
        assertEquals("번역", PipelineDialog.label(Pipeline.TRANSLATE, null));
    }

    @Test
    void executePipelineReusesSingleLlmSessionAppliesSettingsGlossaryAndResumesAfterCancel() throws Exception {
        Path projectFile = tmp.resolve("프로젝트 번역").resolve(ProjectFiles.PROJECT);
        ProjectStore.save(new Project(
                Project.CURRENT_VERSION,
                new Project.Source("a.mp4", 5_000),
                new Project.Meta("t", "", List.of()),
                null, List.of(), List.of(), List.of(), List.of(), "valorant",
                Map.of("import", new Project.Stage("ffmpeg", true))), projectFile);

        List<String> events = new ArrayList<>();
        List<String> stages = new ArrayList<>();
        boolean[] cancelOnTranslate = { true };

        Pipeline.Opener<Transcriber> stt = () -> new Transcriber() {
            { events.add("open stt"); }
            public String name() { return "fake-stt"; }
            public SttResult transcribe(Path audio, DoubleConsumer progress) {
                return new SttResult(1, "fake-stt", List.of(
                        new SttSegment(1, 0, 1_000, "스파이크 설치", "ko", null)));
            }
            public void close() { events.add("close stt"); }
        };
        Pipeline.Opener<Diarizer> diar = () -> new Diarizer() {
            { events.add("open diar"); }
            public String name() { return "fake-diar"; }
            public DiarResult diarize(Path audio, DoubleConsumer progress) {
                return new DiarResult(1, "fake-diar", List.of(new Turn(0, 1_000, "A")));
            }
            public void close() { events.add("close diar"); }
        };
        Pipeline.Opener<LlmClient> llm = () -> new LlmClient() {
            { events.add("open llm"); }
            public String name() { return "fake-llm"; }
            public Response complete(Request request) throws InterruptedException {
                if (request.jsonSchema().contains("\"ja\"")) {
                    if (cancelOnTranslate[0]) {
                        throw new InterruptedException("취소");
                    }
                    return new Response("{\"items\":[{\"id\":\"r1\",\"ja\":\"スパイク設置\"}]}", null, "stop");
                }
                if (request.jsonSchema().contains("\"videoType\"")) {
                    return new Response("{\"videoType\":\"FREE\",\"speakers\":[{\"id\":\"S1\",\"role\":\"INTERVIEWEE\"}]}",
                            null, "stop");
                }
                return new Response("{\"items\":[{\"id\":1,\"action\":\"LINE\",\"newRow\":true,\"flags\":[]}]}",
                        null, "stop");
            }
            public void close() { events.add("close llm"); }
        };

        // 1차: 번역 도중 취소 → 구조화 결과는 보존되고 LLM 세션은 반드시 닫힌다.
        assertThrows(InterruptedException.class, () -> PipelineDialog.executePipeline(
                projectFile, stt, diar, llm, "valorant", tmp.resolve("용어집"), (s, f) -> stages.add(s)));
        assertEquals(List.of("open stt", "close stt", "open diar", "close diar", "open llm", "close llm"), events);
        Project afterCancel = ProjectStore.load(projectFile);
        assertTrue(afterCancel.stages().get(Pipeline.ROWS).done());
        assertFalse(afterCancel.stages().containsKey(Pipeline.TRANSLATE));
        assertNull(afterCancel.rows().getFirst().ja());

        // 2차: 이어 하기 → STT·화자·구조화는 건너뛰고 번역만 실행, 설정 용어집("") 반영.
        events.clear();
        stages.clear();
        cancelOnTranslate[0] = false;
        Project done = PipelineDialog.executePipeline(
                projectFile,
                () -> { throw new AssertionError("STT를 다시 돌리면 안 된다"); },
                () -> { throw new AssertionError("화자 구분을 다시 돌리면 안 된다"); },
                llm,
                PipelineDialog.resolveGlossaryId(new AppSettings("gemma-4-e4b", "", StageEngines.allLocal())),
                tmp.resolve("용어집"),
                (s, f) -> stages.add(s));

        assertEquals(List.of("open llm", "close llm"), events);
        assertTrue(stages.contains(Pipeline.TRANSLATE));
        assertEquals("スパイク設置", done.rows().getFirst().ja());
        assertTrue(done.stages().get(Pipeline.TRANSLATE).done());
        assertNull(done.glossary());
        assertNotNull(StageStore.loadTranslation(projectFile.resolveSibling(ProjectFiles.TRANSLATION)));
    }

    @Test
    void reviewSaveAndPipelineShareProjectLockAndDetectConflictInBothDirections() throws Exception {
        Path projectFile = tmp.resolve("동시 저장 프로젝트").resolve(ProjectFiles.PROJECT);
        Project base = new Project(
                Project.CURRENT_VERSION,
                new Project.Source("a.mp4", 5_000),
                new Project.Meta("t", "", List.of()),
                null, List.of(), List.of(), List.of(), List.of(), "valorant",
                Map.of("import", new Project.Stage("ffmpeg", true)));
        ProjectStore.save(base, projectFile);

        Pipeline.Opener<Transcriber> stt = () -> new Transcriber() {
            public String name() { return "fake-stt"; }
            public SttResult transcribe(Path audio, DoubleConsumer progress) {
                return new SttResult(1, "fake-stt", List.of(
                        new SttSegment(1, 0, 1_000, "스파이크 설치", "ko", null)));
            }
            public void close() {}
        };
        Pipeline.Opener<Diarizer> diar = () -> new Diarizer() {
            public String name() { return "fake-diar"; }
            public DiarResult diarize(Path audio, DoubleConsumer progress) {
                return new DiarResult(1, "fake-diar", List.of(new Turn(0, 1_000, "A")));
            }
            public void close() {}
        };
        Pipeline.Opener<LlmClient> structureOnly = () -> new LlmClient() {
            public String name() { return "fake-llm"; }
            public Response complete(Request request) {
                if (request.jsonSchema().contains("\"videoType\"")) {
                    return new Response("{\"videoType\":\"FREE\",\"speakers\":[{\"id\":\"S1\",\"role\":\"INTERVIEWEE\"}]}",
                            null, "stop");
                }
                return new Response("{\"items\":[{\"id\":1,\"action\":\"LINE\",\"newRow\":true,\"flags\":[]}]}",
                        null, "stop");
            }
            public void close() {}
        };
        // 먼저 구조화까지만 끝낸 상태를 만든다.
        Pipeline.run(projectFile, stt, diar, structureOnly, (s, f) -> {});
        ProjectStore.Loaded windowB = KojaApp.loadProject(projectFile);

        // 1) 번역 도중 다른 창(KojaApp.saveReview)이 일본어를 저장하면 번역 최종 저장이 충돌로 중단되고 검수 저장이 남는다.
        Pipeline.Opener<LlmClient> racingTranslate = () -> new LlmClient() {
            public String name() { return "fake-llm"; }
            public Response complete(Request request) throws IOException {
                Project edited = ReviewEdits.setRowJa(windowB.project(), 0, "手動で入力");
                KojaApp.saveReview(edited, projectFile, windowB.sha256());
                return new Response("{\"items\":[{\"id\":\"r1\",\"ja\":\"自動翻訳\"}]}", null, "stop");
            }
            public void close() {}
        };
        assertThrows(ProjectStore.ConflictException.class, () -> PipelineDialog.executePipeline(
                projectFile,
                () -> { throw new AssertionError("STT"); },
                () -> { throw new AssertionError("DIAR"); },
                racingTranslate, "valorant", tmp.resolve("용어집"), (s, f) -> {}));
        assertEquals("手動で入力", ProjectStore.load(projectFile).rows().getFirst().ja());
        assertFalse(Files.exists(projectFile.resolveSibling(ProjectFiles.TRANSLATION)));

        // 2) 옛 스냅샷으로 KojaApp.saveReview를 다시 부르면 충돌이 발생하고 최신 디스크 내용이 유지된다.
        Project staleEdit = ReviewEdits.setRowJa(windowB.project(), 0, "古い上書き");
        assertThrows(ProjectStore.ConflictException.class,
                () -> KojaApp.saveReview(staleEdit, projectFile, windowB.sha256()));
        assertEquals("手動で入力", ProjectStore.load(projectFile).rows().getFirst().ja());
    }

    @Test
    void saveImportedProjectRejectsOverwriteWhenProjectAppearedDuringImport() throws IOException {
        Path projectFile = tmp.resolve("가져오기 충돌").resolve(ProjectFiles.PROJECT);
        Project imported = new Project(
                Project.CURRENT_VERSION,
                new Project.Source("new.mp4", 5_000),
                new Project.Meta("새 가져오기", "", List.of()),
                null, List.of(), List.of(), List.of(), List.of(), "valorant",
                Map.of("import", new Project.Stage("ffmpeg", true)));

        // 빈 폴더면 정상 저장되고 디스크 지문을 돌려준다.
        String createdStamp = KojaApp.saveImportedProject(imported, projectFile);
        assertEquals(createdStamp, ProjectStore.loadWithStamp(projectFile).sha256());

        // 변환 도중 다른 창이 같은 폴더에 project.json을 만들고 저장한 상황을 재현한다.
        Path conflictFile = tmp.resolve("가져오기 중 생성").resolve(ProjectFiles.PROJECT);
        Project otherWindow = new Project(
                Project.CURRENT_VERSION,
                new Project.Source("dummy.mp4", 3_000),
                new Project.Meta("다른 창 편집본", "", List.of()),
                null, List.of(), List.of(),
                List.of(new Row("r1", RowKind.LINE, 0L, "S1", "원문", "편집된 번역", List.of(1), List.of())),
                List.of(), "valorant", Map.of());
        ProjectStore.save(otherWindow, conflictFile);

        assertThrows(ProjectStore.ConflictException.class, () -> KojaApp.saveImportedProject(imported, conflictFile));
        assertEquals(otherWindow, ProjectStore.load(conflictFile));
    }

    @Test
    void rowRebuildAndInvalidRowsDeleteAbortWithConflictWhenProjectChangedAfterApproval() throws Exception {
        Path projectFile = tmp.resolve("행 재생성 충돌").resolve(ProjectFiles.PROJECT);
        Path rowsFile = projectFile.resolveSibling(ProjectFiles.ROWS);
        Project base = new Project(
                Project.CURRENT_VERSION,
                new Project.Source("a.mp4", 5_000),
                new Project.Meta("t", "", List.of()),
                null, List.of(), List.of(), List.of(), List.of(), "valorant",
                Map.of("import", new Project.Stage("ffmpeg", true)));
        ProjectStore.save(base, projectFile);

        Pipeline.Opener<Transcriber> stt = () -> new Transcriber() {
            public String name() { return "fake-stt"; }
            public SttResult transcribe(Path audio, DoubleConsumer progress) {
                return new SttResult(1, "fake-stt", List.of(
                        new SttSegment(1, 0, 1_000, "스파이크 설치", "ko", null)));
            }
            public void close() {}
        };
        Pipeline.Opener<Diarizer> diar = () -> new Diarizer() {
            public String name() { return "fake-diar"; }
            public DiarResult diarize(Path audio, DoubleConsumer progress) {
                return new DiarResult(1, "fake-diar", List.of(new Turn(0, 1_000, "A")));
            }
            public void close() {}
        };
        Pipeline.Opener<LlmClient> structureOnly = () -> new LlmClient() {
            public String name() { return "fake-llm"; }
            public Response complete(Request request) {
                if (request.jsonSchema().contains("\"videoType\"")) {
                    return new Response("{\"videoType\":\"FREE\",\"speakers\":[{\"id\":\"S1\",\"role\":\"INTERVIEWEE\"}]}",
                            null, "stop");
                }
                return new Response("{\"items\":[{\"id\":1,\"action\":\"LINE\",\"newRow\":true,\"flags\":[]}]}",
                        null, "stop");
            }
            public void close() {}
        };
        Pipeline.run(projectFile, stt, diar, structureOnly, (s, f) -> {});

        // 시나리오 1: rows.json이 없는 상태에서 A가 행 재생성을 승인하고 모델을 받는 동안 B가 일본어를 저장.
        Files.delete(rowsFile);
        ProjectStore.Loaded approved = KojaApp.loadProject(projectFile);
        assertTrue(Pipeline.rebuildsRows(projectFile, approved.project()));

        Project editedByB = ReviewEdits.setRowJa(approved.project(), 0, "다운로드 중 편집");
        String stampAfterB = KojaApp.saveReview(editedByB, projectFile, approved.sha256());

        assertThrows(ProjectStore.ConflictException.class, () -> PipelineDialog.executePipeline(
                projectFile,
                () -> { throw new AssertionError("STT를 열면 안 된다"); },
                () -> { throw new AssertionError("화자 구분을 열면 안 된다"); },
                () -> { throw new AssertionError("LLM을 열면 안 된다"); },
                "valorant", tmp.resolve("용어집"), approved.sha256(), (s, f) -> {}));
        assertEquals("다운로드 중 편집", ProjectStore.load(projectFile).rows().getFirst().ja());
        assertFalse(Files.exists(rowsFile));

        // 시나리오 2: 손상된 rows.json 교체를 승인한 뒤 B가 저장하면 rows.json 삭제도 충돌로 중단된다.
        Files.writeString(rowsFile, "{corrupt", StandardCharsets.UTF_8);
        Project editedAgainByB = ReviewEdits.setRowJa(editedByB, 0, "손상 복구 대기 중 편집");
        KojaApp.saveReview(editedAgainByB, projectFile, stampAfterB);

        assertThrows(ProjectStore.ConflictException.class,
                () -> PipelineDialog.deleteInvalidRowsIfStillNeeded(projectFile, stampAfterB));
        assertTrue(Files.exists(rowsFile));
        assertEquals("손상 복구 대기 중 편집", ProjectStore.load(projectFile).rows().getFirst().ja());
    }

    private static Project projectWithRows(List<Row> rows) {
        return new Project(
                Project.CURRENT_VERSION,
                new Project.Source("a.mp4", 1_000),
                new Project.Meta("t", "", List.of()),
                null, List.of(), List.of(), rows, List.of(), "valorant", Map.of());
    }
}
