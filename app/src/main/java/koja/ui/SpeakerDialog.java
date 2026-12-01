package koja.ui;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.Separator;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.cell.CheckBoxTableCell;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;
import koja.core.Project;
import koja.core.Project.Row;
import koja.core.Project.Speaker;

/**
 * 화자표(speakers) 일괄 편집 대화상자.
 * 이름 수정·확정 여부 변경·화자 추가를 한 번에 편집하고, 적용 시 해당 화자 행의 표시와 SPEAKER_UNSURE를 갱신한다.
 */
final class SpeakerDialog {
    private SpeakerDialog() {}

    private static final class SpeakerEntry {
        final String id;
        final StringProperty name;
        final BooleanProperty confirmed;
        final int rowCount;
        final boolean added;

        SpeakerEntry(String id, String name, boolean confirmed, int rowCount, boolean added) {
            this.id = id;
            this.name = new SimpleStringProperty(name);
            this.confirmed = new SimpleBooleanProperty(confirmed);
            this.rowCount = rowCount;
            this.added = added;
        }
    }

    static Optional<Project> show(Window owner, Project project) {
        Map<String, Integer> counts = new HashMap<>();
        for (Row row : project.rows()) {
            if (row.speakerId() != null) {
                counts.merge(row.speakerId(), 1, Integer::sum);
            }
        }

        ObservableList<SpeakerEntry> entries = FXCollections.observableArrayList();
        for (Speaker s : project.speakers()) {
            entries.add(new SpeakerEntry(s.id(), s.name(), s.confirmed(), counts.getOrDefault(s.id(), 0), false));
        }

        Label summary = new Label();
        Runnable refreshSummary = () -> {
            long unconfirmed = entries.stream().filter(e -> !e.confirmed.get()).count();
            summary.setText("전체 화자 " + entries.size() + "명 · 미확인 " + unconfirmed + "명");
        };
        for (SpeakerEntry entry : entries) {
            entry.confirmed.addListener((obs, oldVal, newVal) -> refreshSummary.run());
        }
        refreshSummary.run();

        TableView<SpeakerEntry> table = new TableView<>(entries);
        table.setEditable(true);
        table.setPlaceholder(new Label("등록된 화자가 없습니다"));

        TableColumn<SpeakerEntry, String> idCol = new TableColumn<>("ID");
        idCol.setPrefWidth(65);
        idCol.setSortable(false);
        idCol.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().id));

        TableColumn<SpeakerEntry, String> nameCol = new TableColumn<>("화자 이름");
        nameCol.setPrefWidth(220);
        nameCol.setSortable(false);
        nameCol.setCellValueFactory(c -> c.getValue().name);
        nameCol.setCellFactory(col -> new TableCell<>() {
            private final TextField field = new TextField();
            private boolean updating;

            {
                field.textProperty().addListener((obs, oldText, newText) -> {
                    if (updating) {
                        return;
                    }
                    SpeakerEntry item = getTableRow() == null ? null : getTableRow().getItem();
                    if (item != null) {
                        item.name.set(newText);
                    }
                });
            }

            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || getTableRow() == null || getTableRow().getItem() == null) {
                    setGraphic(null);
                    setText(null);
                } else {
                    updating = true;
                    try {
                        String text = item == null ? "" : item;
                        if (!field.getText().equals(text)) {
                            field.setText(text);
                        }
                    } finally {
                        updating = false;
                    }
                    setGraphic(field);
                    setText(null);
                }
            }
        });

        TableColumn<SpeakerEntry, Boolean> confirmedCol = new TableColumn<>("확정");
        confirmedCol.setPrefWidth(70);
        confirmedCol.setSortable(false);
        confirmedCol.setEditable(true);
        confirmedCol.setCellValueFactory(c -> c.getValue().confirmed);
        confirmedCol.setCellFactory(CheckBoxTableCell.forTableColumn(confirmedCol));

        TableColumn<SpeakerEntry, String> countCol = new TableColumn<>("발언 행");
        countCol.setPrefWidth(75);
        countCol.setSortable(false);
        countCol.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().rowCount + "행"));

        table.getColumns().addAll(java.util.List.of(idCol, nameCol, confirmedCol, countCol));

        TextField newNameField = new TextField();
        newNameField.setPromptText("새 화자 이름 (예: 선수A, 인터뷰어)");
        HBox.setHgrow(newNameField, Priority.ALWAYS);
        CheckBox newConfirmed = new CheckBox("확정");
        newConfirmed.setSelected(true);
        Button addButton = new Button("화자 추가");
        addButton.setOnAction(e -> {
            String trimmed = newNameField.getText() == null ? "" : newNameField.getText().trim();
            if (trimmed.isEmpty()) {
                return;
            }
            int nextNum = 1;
            while (containsId(entries, "S" + nextNum)) {
                nextNum++;
            }
            SpeakerEntry created = new SpeakerEntry("S" + nextNum, trimmed, newConfirmed.isSelected(), 0, true);
            created.confirmed.addListener((obs, oldVal, newVal) -> refreshSummary.run());
            entries.add(created);
            newNameField.clear();
            refreshSummary.run();
        });
        HBox addBar = new HBox(8, newNameField, newConfirmed, addButton);
        addBar.setAlignment(Pos.CENTER_LEFT);

        Label note = new Label("미확인 화자를 '확정'으로 바꾸면 해당 화자 행의 화자 확인(SPEAKER_UNSURE) 플래그가 함께 해제됩니다.");
        note.setWrapText(true);
        note.setStyle("-fx-text-fill: #555555; -fx-font-size: 11px;");

        Stage dialog = new Stage();
        dialog.initOwner(owner);
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.setTitle("화자 편집");

        Project[] result = new Project[1];
        Button applyButton = new Button("적용");
        applyButton.setDefaultButton(true);
        Button cancelButton = new Button("취소");
        cancelButton.setCancelButton(true);

        applyButton.setOnAction(e -> {
            for (SpeakerEntry entry : entries) {
                if (entry.name.get() == null || entry.name.get().trim().isEmpty()) {
                    Alert alert = new Alert(Alert.AlertType.WARNING, entry.id + "의 화자 이름이 비어 있습니다.");
                    alert.initOwner(dialog);
                    alert.setHeaderText("화자 이름을 입력하세요");
                    alert.showAndWait();
                    return;
                }
            }
            Project updated = project;
            for (SpeakerEntry entry : entries) {
                if (entry.added) {
                    updated = ReviewEdits.addSpeaker(updated, entry.name.get(), entry.confirmed.get());
                } else {
                    updated = ReviewEdits.updateSpeaker(updated, entry.id, entry.name.get(), entry.confirmed.get());
                }
            }
            result[0] = updated;
            dialog.close();
        });
        cancelButton.setOnAction(e -> dialog.close());

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox actions = new HBox(8, spacer, cancelButton, applyButton);

        VBox root = new VBox(10, summary, table, new Separator(), addBar, note, actions);
        root.setPadding(new Insets(14));
        VBox.setVgrow(table, Priority.ALWAYS);

        dialog.setScene(new Scene(root, 490, 420));
        dialog.showAndWait();
        return Optional.ofNullable(result[0]);
    }

    private static boolean containsId(ObservableList<SpeakerEntry> entries, String id) {
        for (SpeakerEntry e : entries) {
            if (e.id.equals(id)) {
                return true;
            }
        }
        return false;
    }
}
