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
import java.util.List;
import java.util.Map;
import koja.core.Project;
import koja.core.Project.SttSegment;
import koja.core.ProjectFiles;
import koja.core.ProjectStore;
import koja.core.StageStore;
import koja.core.StageStore.RowsResult;
import koja.core.StageStore.SttResult;
import koja.engine.LlamaModel;
import koja.engine.Pipeline;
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

        assertTrue(PipelineDialog.needsLlm(true, true, projectFile, emptySegments));
        assertTrue(PipelineDialog.needsLlm(true, false, projectFile, withSegments));
        assertFalse(PipelineDialog.needsLlm(false, false, projectFile, withSegments));

        // STT 완료 후 화자 구분 중 취소하면 project.sttSegments는 비어 있지만 stt.json에 발언이 있다.
        StageStore.saveStt(new SttResult(StageStore.CURRENT_VERSION, "whisper",
                List.of(new SttSegment(1, 0, 500, "안녕", "ko", null))), sttFile);
        assertTrue(PipelineDialog.needsLlm(true, false, projectFile, emptySegments));

        // stt.json 자체에 발언이 0개일 때만 LLM을 건너뛴다.
        StageStore.saveStt(new SttResult(StageStore.CURRENT_VERSION, "whisper", List.of()), sttFile);
        assertFalse(PipelineDialog.needsLlm(true, false, projectFile, emptySegments));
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
    void detectsCorruptedAndMismatchedRowsJsonForRecovery() throws IOException {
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
    void formatsStageLabelsIncludingStructuring() {
        assertEquals("음성 인식(STT)", PipelineDialog.label(Pipeline.STT, LlamaModel.GEMMA_4_E4B));
        assertEquals("화자 구분", PipelineDialog.label(Pipeline.DIAR, LlamaModel.GEMMA_4_E4B));
        assertTrue(PipelineDialog.label(Pipeline.ROWS, LlamaModel.GEMMA_4_E4B).startsWith("구조화"));
        assertTrue(PipelineDialog.label(Pipeline.ROWS, LlamaModel.GEMMA_4_26B).contains("26B"));
        assertEquals("구조화", PipelineDialog.label(Pipeline.ROWS, null));
    }
}
