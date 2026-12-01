package koja.ui;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Separator;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.StringConverter;
import koja.engine.LlamaModel;
import koja.runtime.AppPaths;
import koja.runtime.AppSettings;
import koja.runtime.AppSettings.EngineMode;
import koja.runtime.AppSettings.LoadResult;
import koja.runtime.AppSettings.StageEngines;
import koja.runtime.ModelStore;

/**
 * 앱 설정 대화상자: 로컬 LLM 모델(D-044·D-046), 게임 용어집(D-012), 단계별 엔진 선택 골격(D-004).
 */
final class SettingsDialog {
    private record GlossaryOption(String id, String label) {}

    private SettingsDialog() {}

    /** 설정의 모델 ID를 {@link LlamaModel}로 해석한다. 알 수 없는 값이면 기본 모델(E4B)을 돌려준다. */
    static LlamaModel resolveModel(AppSettings settings) {
        String id = settings == null ? AppSettings.DEFAULT_LLM_MODEL : settings.llmModel();
        for (LlamaModel model : LlamaModel.values()) {
            if (model.id().equals(id)) {
                return model;
            }
        }
        return LlamaModel.DEFAULT;
    }

    static void show(Window owner) {
        LoadResult loaded = AppSettings.loadSafely();
        AppSettings initial = loaded.settings();

        VBox root = new VBox(12);
        root.setPadding(new Insets(16));

        if (loaded.hasWarning()) {
            Label warn = new Label(loaded.warning());
            warn.setWrapText(true);
            warn.setStyle("-fx-background-color: #FFF3E0; -fx-border-color: #FB8C00; -fx-padding: 8;");
            root.getChildren().add(warn);
        }

        // 1. 로컬 LLM 모델 선택 (D-044, D-046)
        Label llmTitle = new Label("로컬 LLM 모델 (구조화·번역)");
        llmTitle.setStyle("-fx-font-weight: bold;");

        ComboBox<LlamaModel> modelBox = new ComboBox<>();
        modelBox.getItems().addAll(LlamaModel.values());
        modelBox.setValue(resolveModel(initial));
        modelBox.setMaxWidth(Double.MAX_VALUE);
        modelBox.setConverter(new StringConverter<>() {
            @Override
            public String toString(LlamaModel m) {
                return m == null ? "" : m.displayName();
            }

            @Override
            public LlamaModel fromString(String s) {
                return null;
            }
        });

        Label modelInfo = new Label();
        modelInfo.setWrapText(true);
        modelInfo.setStyle("-fx-text-fill: #555555; -fx-font-size: 11px;");
        Runnable updateModelInfo = () -> modelInfo.setText(describeModel(modelBox.getValue()));
        updateModelInfo.run();
        modelBox.setOnAction(e -> updateModelInfo.run());

        // 2. 게임 용어집 선택 (D-012)
        Label glossaryTitle = new Label("게임 용어집");
        glossaryTitle.setStyle("-fx-font-weight: bold;");

        List<GlossaryOption> glossaryOptions = new ArrayList<>();
        glossaryOptions.add(new GlossaryOption(AppSettings.DEFAULT_GLOSSARY, "발로란트 (valorant) — 기본"));
        glossaryOptions.add(new GlossaryOption(AppSettings.NO_GLOSSARY, "사용 안 함"));
        GlossaryOption selectedGlossary = glossaryOptions.stream()
                .filter(o -> o.id().equals(initial.glossary()))
                .findFirst()
                .orElseGet(() -> {
                    GlossaryOption custom = new GlossaryOption(initial.glossary(), initial.glossary() + " (사용자 지정)");
                    glossaryOptions.add(custom);
                    return custom;
                });

        ComboBox<GlossaryOption> glossaryBox = new ComboBox<>();
        glossaryBox.getItems().addAll(glossaryOptions);
        glossaryBox.setValue(selectedGlossary);
        glossaryBox.setMaxWidth(Double.MAX_VALUE);
        glossaryBox.setConverter(new StringConverter<>() {
            @Override
            public String toString(GlossaryOption o) {
                return o == null ? "" : o.label();
            }

            @Override
            public GlossaryOption fromString(String s) {
                return null;
            }
        });

        Label glossaryInfo = new Label("번역 단계(7단계)와 새로 가져오는 프로젝트의 기본 용어집으로 사용됩니다.");
        glossaryInfo.setWrapText(true);
        glossaryInfo.setStyle("-fx-text-fill: #555555; -fx-font-size: 11px;");

        // 3. 단계별 로컬/외부 엔진 설정 골격 (D-004, 외부 API는 M6 예정)
        Label enginesTitle = new Label("단계별 AI 엔진 (로컬 / 외부 API)");
        enginesTitle.setStyle("-fx-font-weight: bold;");

        StageEngines initEngines = initial.engines();
        ComboBox<EngineMode> sttBox = engineModeBox(initEngines.stt());
        ComboBox<EngineMode> diarBox = engineModeBox(initEngines.diar());
        ComboBox<EngineMode> structureBox = engineModeBox(initEngines.structure());
        ComboBox<EngineMode> translateBox = engineModeBox(initEngines.translate());
        ComboBox<EngineMode> visionBox = engineModeBox(initEngines.vision());

        GridPane grid = new GridPane();
        grid.setHgap(12);
        grid.setVgap(8);
        grid.addRow(0, new Label("음성 인식 (STT)"), sttBox);
        grid.addRow(1, new Label("화자 구분"), diarBox);
        grid.addRow(2, new Label("구조화 (5단계)"), structureBox);
        grid.addRow(3, new Label("번역 (7단계)"), translateBox);
        grid.addRow(4, new Label("화자 이름 (비전, 6단계)"), visionBox);

        Label engineNote = new Label("외부 API 어댑터는 M6에서 지원 예정입니다. 현재 실행은 로컬 엔진으로 동작합니다.");
        engineNote.setWrapText(true);
        engineNote.setStyle("-fx-text-fill: #555555; -fx-font-size: 11px;");

        Stage dialog = new Stage();
        dialog.initOwner(owner);
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.setTitle("설정");

        Button saveButton = new Button("저장");
        saveButton.setDefaultButton(true);
        Button cancelButton = new Button("취소");
        cancelButton.setCancelButton(true);

        saveButton.setOnAction(e -> {
            LlamaModel chosenModel = modelBox.getValue() == null ? LlamaModel.DEFAULT : modelBox.getValue();
            GlossaryOption chosenGlossary = glossaryBox.getValue();
            String glossaryId = chosenGlossary == null ? AppSettings.DEFAULT_GLOSSARY : chosenGlossary.id();
            StageEngines engines = new StageEngines(
                    sttBox.getValue(),
                    diarBox.getValue(),
                    structureBox.getValue(),
                    translateBox.getValue(),
                    visionBox.getValue());
            AppSettings next = new AppSettings(chosenModel.id(), glossaryId, engines);
            try {
                AppSettings.saveDefault(next);
                dialog.close();
            } catch (IOException | RuntimeException ex) {
                Alert alert = new Alert(Alert.AlertType.ERROR, ex.getMessage());
                alert.initOwner(dialog);
                alert.setHeaderText("설정을 저장할 수 없습니다");
                alert.showAndWait();
            }
        });
        cancelButton.setOnAction(e -> dialog.close());

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox actions = new HBox(8, spacer, cancelButton, saveButton);
        actions.setAlignment(Pos.CENTER_RIGHT);

        root.getChildren().addAll(
                llmTitle, modelBox, modelInfo,
                new Separator(),
                glossaryTitle, glossaryBox, glossaryInfo,
                new Separator(),
                enginesTitle, grid, engineNote,
                new Separator(),
                actions);

        dialog.setScene(new Scene(root, 470, loaded.hasWarning() ? 520 : 475));
        dialog.showAndWait();
    }

    private static ComboBox<EngineMode> engineModeBox(EngineMode initial) {
        ComboBox<EngineMode> box = new ComboBox<>();
        box.getItems().addAll(EngineMode.LOCAL, EngineMode.EXTERNAL);
        box.setValue(initial == null ? EngineMode.LOCAL : initial);
        box.setPrefWidth(200);
        box.setConverter(new StringConverter<>() {
            @Override
            public String toString(EngineMode mode) {
                if (mode == null) {
                    return "";
                }
                return mode == EngineMode.LOCAL ? "로컬 엔진" : "외부 API (M6 예정)";
            }

            @Override
            public EngineMode fromString(String s) {
                return null;
            }
        });
        return box;
    }

    private static String describeModel(LlamaModel model) {
        if (model == null) {
            return "";
        }
        String size = String.format(Locale.ROOT, "%.1f GB", model.spec().expectedSize() / 1e9);
        String recommendation = switch (model) {
            case GEMMA_4_E4B -> "VRAM 8GB 이상 권장 (GPU 전부 적재, 기본 모델)";
            case GEMMA_4_26B -> "VRAM 10GB+ · RAM 32GB 권장 (선택 설치, 처리 시간 약 3배)";
        };
        String status = modelInstallStatus(model);
        return "파일 크기: 약 " + size + " · " + status + "\n" + recommendation;
    }

    private static String modelInstallStatus(LlamaModel model) {
        try (ModelStore store = new ModelStore(AppPaths.modelsDir())) {
            return store.isInstalled(model.spec()) ? "설치됨" : "미설치 (처리 실행 시 다운로드)";
        } catch (RuntimeException e) {
            return "설치 여부 확인 불가";
        }
    }
}
