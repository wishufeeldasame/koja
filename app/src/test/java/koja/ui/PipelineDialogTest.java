package koja.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import koja.core.Project;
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
    void decidesWhenLlmIsNeeded() {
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
                List.of(new Project.SttSegment(1, 0, 500, "안녕", "ko", null)),
                List.of(), List.of(), null, Map.of());

        assertTrue(PipelineDialog.needsLlm(true, true, emptySegments));
        assertFalse(PipelineDialog.needsLlm(true, false, emptySegments));
        assertTrue(PipelineDialog.needsLlm(true, false, withSegments));
        assertFalse(PipelineDialog.needsLlm(false, false, withSegments));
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
    void formatsStageLabelsIncludingStructuring() {
        assertEquals("음성 인식(STT)", PipelineDialog.label(Pipeline.STT, LlamaModel.GEMMA_4_E4B));
        assertEquals("화자 구분", PipelineDialog.label(Pipeline.DIAR, LlamaModel.GEMMA_4_E4B));
        assertTrue(PipelineDialog.label(Pipeline.ROWS, LlamaModel.GEMMA_4_E4B).startsWith("구조화"));
        assertTrue(PipelineDialog.label(Pipeline.ROWS, LlamaModel.GEMMA_4_26B).contains("26B"));
        assertEquals("구조화", PipelineDialog.label(Pipeline.ROWS, null));
    }
}
