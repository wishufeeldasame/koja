package koja.ui;

import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;
import java.util.function.LongConsumer;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.control.TitledPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import koja.core.Project.SttSegment;
import koja.core.Timecode;

/**
 * D-033 숨긴 구간(ignoredSegIds) 접기/펼치기 패널.
 * 기본 상태는 접혀 있으며, 펼쳐서 구간을 확인하거나 LINE 행으로 되살릴 수 있다.
 */
final class HiddenSegmentsPane extends TitledPane {
    private final ObservableList<SttSegment> items = FXCollections.observableArrayList();
    private final TableView<SttSegment> table = new TableView<>(items);
    private final Button restoreButton = new Button("선택 구간 행으로 되살리기");
    private Map<String, String> speakerNames = Map.of();

    HiddenSegmentsPane(LongConsumer onSeek, IntConsumer onRestore) {
        setText("숨긴 구간 (0개)");
        setExpanded(false);
        setAnimated(false);

        table.setPlaceholder(new Label("숨긴 구간이 없습니다"));
        table.setPrefHeight(160);
        table.setMinHeight(110);
        table.setMaxHeight(220);

        TableColumn<SttSegment, String> timeCol = new TableColumn<>("시간");
        timeCol.setPrefWidth(115);
        timeCol.setSortable(false);
        timeCol.setCellValueFactory(c -> {
            SttSegment seg = c.getValue();
            String span = Timecode.format(ReviewEdits.segmentStartMs(seg)) + " ~ " + Timecode.format(seg.endMs());
            return new ReadOnlyStringWrapper(span);
        });

        TableColumn<SttSegment, String> speakerCol = new TableColumn<>("화자");
        speakerCol.setPrefWidth(110);
        speakerCol.setSortable(false);
        speakerCol.setCellValueFactory(c -> {
            String id = c.getValue().speakerId();
            String name = id == null ? "" : speakerNames.getOrDefault(id, id);
            return new ReadOnlyStringWrapper(name);
        });

        TableColumn<SttSegment, String> langCol = new TableColumn<>("언어");
        langCol.setPrefWidth(55);
        langCol.setSortable(false);
        langCol.setCellValueFactory(c -> new ReadOnlyStringWrapper(
                c.getValue().lang() == null ? "" : c.getValue().lang()));

        TableColumn<SttSegment, String> textCol = new TableColumn<>("원문 / 한국어 후보");
        textCol.setPrefWidth(420);
        textCol.setSortable(false);
        textCol.setCellValueFactory(c -> new ReadOnlyStringWrapper(formatSegmentText(c.getValue())));

        table.getColumns().addAll(List.of(timeCol, speakerCol, langCol, textCol));
        table.setRowFactory(t -> {
            TableRow<SttSegment> row = new TableRow<>();
            row.setOnMouseClicked(e -> {
                if (row.isEmpty()) {
                    return;
                }
                SttSegment seg = row.getItem();
                onSeek.accept(ReviewEdits.segmentStartMs(seg));
                if (e.getClickCount() == 2) {
                    onRestore.accept(seg.id());
                }
            });
            return row;
        });

        restoreButton.setDisable(true);
        table.getSelectionModel().selectedItemProperty().addListener((obs, old, sel) ->
                restoreButton.setDisable(sel == null));
        restoreButton.setOnAction(e -> {
            SttSegment selected = table.getSelectionModel().getSelectedItem();
            if (selected != null) {
                onRestore.accept(selected.id());
            }
        });

        Label hint = new Label("클릭: 영상 이동 · 더블클릭 또는 버튼: 행(LINE)으로 되살리기");
        hint.setStyle("-fx-text-fill: #666666; -fx-font-size: 11px;");
        HBox bar = new HBox(10, restoreButton, hint);
        bar.setAlignment(Pos.CENTER_LEFT);

        VBox content = new VBox(6, bar, table);
        content.setPadding(new Insets(6));
        VBox.setVgrow(table, Priority.ALWAYS);
        setContent(content);
    }

    void update(List<SttSegment> segments, Map<String, String> speakerNames) {
        this.speakerNames = speakerNames;
        items.setAll(segments);
        table.refresh();
        setText("숨긴 구간 (" + segments.size() + "개)");
    }

    private static String formatSegmentText(SttSegment seg) {
        String text = seg.text() == null ? "" : seg.text();
        if (!"ko".equals(seg.lang()) && seg.ko() != null && seg.ko().text() != null && !seg.ko().text().isBlank()) {
            return text + "  [한국어 후보: " + seg.ko().text() + "]";
        }
        return text;
    }
}
