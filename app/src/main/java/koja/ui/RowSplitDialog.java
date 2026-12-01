package koja.ui;

import java.util.Optional;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.StringConverter;
import koja.core.Project;
import koja.core.Project.Row;
import koja.core.Project.RowKind;
import koja.core.StageStore.RowsResult;
import koja.core.Timecode;
import koja.ui.RowSplitMerge.SplitPlan;

/** 선택한 검수 행을 앞·뒤 두 행으로 나누는 대화상자. */
final class RowSplitDialog {
    private RowSplitDialog() {}

    static Optional<Project> show(Window owner, Project project, int rowIndex, RowsResult rowsResult) {
        Row row = project.rows().get(rowIndex);
        boolean questionJa = row.kind() == RowKind.QUESTION_JA;
        boolean multiSegment = row.segIds().size() >= 2;
        SplitPlan initial = RowSplitMerge.defaultSplitPlan(project, rowIndex, rowsResult);

        VBox content = new VBox(10);
        content.setPadding(new Insets(14));

        Label timePreview = new Label();
        timePreview.setStyle("-fx-text-fill: #555555; -fx-font-size: 11px;");

        TextField firstKoField = new TextField(initial.firstKo() == null ? "" : initial.firstKo());
        TextField secondKoField = new TextField(initial.secondKo() == null ? "" : initial.secondKo());
        TextField firstJaField = new TextField(initial.firstJa() == null ? "" : initial.firstJa());
        TextField secondJaField = new TextField(initial.secondJa() == null ? "" : initial.secondJa());

        ComboBox<Integer> segSplitBox = new ComboBox<>();
        if (multiSegment) {
            for (int i = 1; i < row.segIds().size(); i++) {
                segSplitBox.getItems().add(i);
            }
            segSplitBox.setValue(initial.segSplitIndex());
            segSplitBox.setConverter(new StringConverter<>() {
                @Override
                public String toString(Integer idx) {
                    if (idx == null || idx <= 0 || idx >= row.segIds().size()) {
                        return "";
                    }
                    SplitPlan plan = RowSplitMerge.splitPlanAtSegment(project, rowIndex, idx, rowsResult);
                    int leftLast = row.segIds().get(idx - 1);
                    int rightFirst = row.segIds().get(idx);
                    String time = plan.secondStartMs() == null ? "" : " (" + Timecode.format(plan.secondStartMs()) + ")";
                    return "구간 #" + leftLast + "까지 / #" + rightFirst + "부터" + time;
                }

                @Override
                public Integer fromString(String s) {
                    return null;
                }
            });
            segSplitBox.setOnAction(e -> {
                Integer idx = segSplitBox.getValue();
                if (idx == null) {
                    return;
                }
                SplitPlan plan = RowSplitMerge.splitPlanAtSegment(project, rowIndex, idx, rowsResult);
                firstKoField.setText(plan.firstKo() == null ? "" : plan.firstKo());
                secondKoField.setText(plan.secondKo() == null ? "" : plan.secondKo());
                firstJaField.setText(plan.firstJa() == null ? "" : plan.firstJa());
                secondJaField.setText(plan.secondJa() == null ? "" : plan.secondJa());
                updateTimePreview(timePreview, questionJa, row.startMs(), plan.secondStartMs(),
                        plan.textPreservedFromRow());
            });
            HBox segRow = new HBox(8, new Label("STT 구간 분리 지점"), segSplitBox);
            segRow.setAlignment(Pos.CENTER_LEFT);
            content.getChildren().add(segRow);
        }

        updateTimePreview(timePreview, questionJa, row.startMs(), initial.secondStartMs(),
                initial.textPreservedFromRow());
        if (!questionJa) {
            Runnable refreshPreview = () -> {
                int segSplit = multiSegment && segSplitBox.getValue() != null ? segSplitBox.getValue() : 0;
                Long nextStart = RowSplitMerge.estimateSecondStartMs(
                        project, row, segSplit, firstKoField.getText(), secondKoField.getText(), rowsResult);
                updateTimePreview(timePreview, false, row.startMs(), nextStart, false);
            };
            firstKoField.textProperty().addListener((obs, oldText, newText) -> refreshPreview.run());
            secondKoField.textProperty().addListener((obs, oldText, newText) -> refreshPreview.run());
        }

        if (questionJa) {
            content.getChildren().addAll(
                    new Label("앞 행 일본어 질문"), firstJaField,
                    new Label("뒤 행 일본어 질문"), secondJaField,
                    timePreview);
        } else {
            content.getChildren().addAll(
                    new Label("앞 행 한국어"), firstKoField,
                    new Label("뒤 행 한국어"), secondKoField);
            boolean showJa = row.ja() != null && !row.ja().isBlank();
            if (showJa) {
                content.getChildren().addAll(
                        new Label("앞 행 일본어"), firstJaField,
                        new Label("뒤 행 일본어"), secondJaField);
            }
            content.getChildren().add(timePreview);
        }

        Stage dialog = new Stage();
        dialog.initOwner(owner);
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.setTitle("행 분리");

        Project[] result = new Project[1];
        Button splitButton = new Button("분리");
        splitButton.setDefaultButton(true);
        Button cancelButton = new Button("취소");
        cancelButton.setCancelButton(true);

        splitButton.setOnAction(e -> {
            int segSplit = multiSegment && segSplitBox.getValue() != null ? segSplitBox.getValue() : 0;
            try {
                result[0] = RowSplitMerge.splitRow(
                        project,
                        rowIndex,
                        segSplit,
                        questionJa ? null : firstKoField.getText(),
                        questionJa ? null : secondKoField.getText(),
                        firstJaField.getText(),
                        secondJaField.getText(),
                        rowsResult);
                dialog.close();
            } catch (IllegalArgumentException ex) {
                Alert alert = new Alert(Alert.AlertType.WARNING, ex.getMessage());
                alert.initOwner(dialog);
                alert.setHeaderText("행을 분리할 수 없습니다");
                alert.showAndWait();
            }
        });
        cancelButton.setOnAction(e -> dialog.close());

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox actions = new HBox(8, spacer, cancelButton, splitButton);
        content.getChildren().add(actions);

        dialog.setScene(new Scene(content, 480, questionJa ? 240 : (row.ja() != null && !row.ja().isBlank() ? 360 : 260)));
        dialog.showAndWait();
        return Optional.ofNullable(result[0]);
    }

    private static void updateTimePreview(
            Label label, boolean questionJa, Long firstStart, Long secondStart, boolean textPreservedFromRow) {
        String suffix = textPreservedFromRow ? "\n현재 행의 편집·구조화 텍스트를 유지해 나눴습니다. 앞·뒤 내용을 확인하세요." : "";
        if (questionJa) {
            label.setText("일본어 질문(QUESTION_JA) 행은 타임라인과 화자가 비워집니다." + suffix);
            return;
        }
        label.setText("앞 행 시각: " + Timecode.format(firstStart) + "  ·  뒤 행 시각: " + Timecode.format(secondStart) + suffix);
    }
}
