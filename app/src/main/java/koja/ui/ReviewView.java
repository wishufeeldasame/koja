package koja.ui;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.Separator;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;
import koja.core.Project;
import koja.core.Project.Flag;
import koja.core.Project.Row;
import koja.core.Project.RowKind;
import koja.core.Project.VideoType;
import koja.core.ProjectFiles;
import koja.core.StageStore.RowsResult;
import koja.core.Timecode;
import koja.ui.ReviewEdits.HiddenItem;
import koja.ui.ReviewEdits.RowsLoadResult;

/** 검수 화면: 왼쪽 영상, 오른쪽 행 표·편집 도구·숨긴 구간(D-033). 행을 누르면 그 시간으로 영상이 이동한다. */
final class ReviewView extends SplitPane {
    private final ObservableList<Row> rows = FXCollections.observableArrayList();
    private final TableView<Row> table = new TableView<>(rows);
    private final VideoPlayerPane player = new VideoPlayerPane();

    private final ComboBox<VideoType> videoTypeBox = new ComboBox<>();
    private final Button speakersButton = new Button("화자 편집…");
    private final Button splitButton = new Button("분리…");
    private final Button mergeButton = new Button("아래와 병합");
    private final Button hideButton = new Button("숨기기");
    private final MenuButton flagMenu = new MenuButton("플래그");
    private final MenuItem toggleSpeakerFlagItem = new MenuItem("화자 확인 토글");
    private final MenuItem toggleTextFlagItem = new MenuItem("내용 확인 토글");
    private final MenuItem clearFlagsItem = new MenuItem("플래그 모두 해제");
    private final Label warningBanner = new Label();
    private final HiddenSegmentsPane hiddenPane;

    private Project project;
    private Path file;
    private RowsResult rowsResult;
    private Map<String, String> speakerNames = Map.of();
    private boolean dirty;
    private boolean syncing;
    private ReviewCells.EditCell activeCell;

    ReviewView() {
        HBox toolbar = buildToolbar();
        warningBanner.setWrapText(true);
        warningBanner.setMaxWidth(Double.MAX_VALUE);
        warningBanner.setStyle("-fx-background-color: #FFF3E0; -fx-border-color: #FB8C00; -fx-padding: 6 8;");
        warningBanner.setVisible(false);
        warningBanner.setManaged(false);
        configureTable();
        hiddenPane = new HiddenSegmentsPane(player::seek, this::restoreIgnored);

        VBox right = new VBox(4, toolbar, warningBanner, table, hiddenPane);
        VBox.setVgrow(table, Priority.ALWAYS);

        getItems().addAll(player, right);
        setDividerPositions(0.38);
        updateActionButtons();
    }

    private HBox buildToolbar() {
        videoTypeBox.getItems().add(null);
        videoTypeBox.getItems().addAll(VideoType.values());
        videoTypeBox.setConverter(new StringConverter<>() {
            @Override
            public String toString(VideoType type) {
                return ReviewCells.videoTypeLabel(type);
            }

            @Override
            public VideoType fromString(String s) {
                return null;
            }
        });
        videoTypeBox.setDisable(true);
        videoTypeBox.setOnAction(e -> {
            if (syncing || project == null) {
                return;
            }
            VideoType chosen = videoTypeBox.getValue();
            if (!Objects.equals(chosen, project.videoType())) {
                commitActiveEdit();
                applyEdit(ReviewEdits.setVideoType(project, chosen), selectedRowIndex());
            }
        });

        speakersButton.setDisable(true);
        speakersButton.setOnAction(e -> editSpeakers());
        splitButton.setOnAction(e -> splitSelected());
        mergeButton.setOnAction(e -> mergeSelected());
        hideButton.setOnAction(e -> hideSelected());

        toggleSpeakerFlagItem.setOnAction(e -> toggleSelectedFlag(Flag.SPEAKER_UNSURE));
        toggleTextFlagItem.setOnAction(e -> toggleSelectedFlag(Flag.TEXT_UNSURE));
        clearFlagsItem.setOnAction(e -> clearSelectedFlags());
        flagMenu.getItems().addAll(toggleSpeakerFlagItem, toggleTextFlagItem, new SeparatorMenuItem(), clearFlagsItem);

        HBox bar = new HBox(6,
                new Label("영상 유형"), videoTypeBox,
                new Separator(Orientation.VERTICAL),
                speakersButton,
                new Separator(Orientation.VERTICAL),
                splitButton, mergeButton, hideButton, flagMenu);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(6, 8, 4, 8));
        return bar;
    }

    private void configureTable() {
        table.setEditable(true);
        table.setPlaceholder(new Label("행이 없습니다"));
        table.getColumns().addAll(List.of(
                column("시간", 68, r -> Timecode.format(r.startMs())),
                kindColumn(),
                speakerColumn(),
                textColumn("한국어", 270, r -> r.kind() == RowKind.QUESTION_JA ? "" : nullToEmpty(r.ko()), true),
                textColumn("일본어", 270, r -> nullToEmpty(r.ja()), false),
                flagColumn()));

        table.getSelectionModel().selectedIndexProperty().addListener((obs, oldIdx, newIdx) -> updateActionButtons());
        // 선택 변경이 아니라 클릭에 반응한다. 셀 편집 후 행이 교체될 때 영상이 다시 튀지 않게 하려고.
        table.setRowFactory(t -> {
            TableRow<Row> row = new TableRow<>() {
                @Override
                protected void updateItem(Row item, boolean empty) {
                    super.updateItem(item, empty);
                    ReviewCells.applyRowStyle(this, item, empty);
                }
            };
            row.selectedProperty().addListener((obs, was, sel) ->
                    ReviewCells.applyRowStyle(row, row.getItem(), row.isEmpty()));
            row.setOnMouseClicked(e -> {
                if (!row.isEmpty()) {
                    player.seek(row.getItem().startMs());
                }
            });
            row.setContextMenu(buildRowContextMenu(row));
            return row;
        });
    }

    private ContextMenu buildRowContextMenu(TableRow<Row> row) {
        MenuItem toggleSpeaker = new MenuItem("화자 확인(SPEAKER_UNSURE) 토글");
        MenuItem toggleText = new MenuItem("내용 확인(TEXT_UNSURE) 토글");
        MenuItem clearAll = new MenuItem("플래그 모두 해제");
        MenuItem split = new MenuItem("행 분리…");
        MenuItem merge = new MenuItem("아래 행과 병합");
        MenuItem hide = new MenuItem("숨긴 구간으로 이동");

        ContextMenu menu = new ContextMenu(
                toggleSpeaker, toggleText, clearAll,
                new SeparatorMenuItem(),
                split, merge, hide);
        menu.setOnShowing(e -> {
            if (row.isEmpty() || project == null) {
                menu.hide();
                return;
            }
            int idx = row.getIndex();
            Row item = row.getItem();
            table.getSelectionModel().select(idx);
            toggleSpeaker.setDisable(item.kind() == RowKind.QUESTION_JA);
            clearAll.setDisable(item.flags().isEmpty());
            boolean canMergeNext = idx + 1 < project.rows().size()
                    && RowSplitMerge.canMerge(item, project.rows().get(idx + 1), rowsResult);
            merge.setDisable(!canMergeNext);
            hide.setDisable(!ReviewEdits.canHideRow(project, idx, rowsResult));
        });
        toggleSpeaker.setOnAction(e -> toggleSelectedFlag(Flag.SPEAKER_UNSURE));
        toggleText.setOnAction(e -> toggleSelectedFlag(Flag.TEXT_UNSURE));
        clearAll.setOnAction(e -> clearSelectedFlags());
        split.setOnAction(e -> splitSelected());
        merge.setOnAction(e -> mergeSelected());
        hide.setOnAction(e -> hideSelected());
        return menu;
    }

    /** 실패할 수 있는 준비를 먼저 끝낸다. 도중에 예외가 나면 이전 프로젝트와 저장 대상이 그대로 남는다. */
    void show(Project project, Path file) {
        Path video = ProjectFiles.playbackVideo(file, project);
        RowsLoadResult loadedRows = ReviewEdits.loadRowsResult(file, project);
        this.project = project;
        this.file = file;
        this.rowsResult = loadedRows.rows();
        this.dirty = false;
        warningBanner.setText(loadedRows.hasWarning() ? loadedRows.warning() : "");
        warningBanner.setVisible(loadedRows.hasWarning());
        warningBanner.setManaged(loadedRows.hasWarning());
        syncViewFromProject(-1);
        player.load(video);
    }

    /** 편집 중인 셀이 있으면 그 입력을 반영한다. 저장·버림 확인 전에 부른다. */
    void commitActiveEdit() {
        if (activeCell != null) {
            activeCell.commitCurrentText();
        }
    }

    /** 편집 내용이 반영된 현재 프로젝트. 열린 프로젝트가 없으면 null. */
    Project edited() {
        return project;
    }

    Path file() {
        return file;
    }

    boolean dirty() {
        return dirty;
    }

    void markSaved(Project saved) {
        this.project = saved;
        this.dirty = false;
        syncViewFromProject(selectedRowIndex());
    }

    void dispose() {
        player.dispose();
    }

    private void applyEdit(Project next, int selectIndex) {
        if (next == project || Objects.equals(next, project)) {
            return;
        }
        this.project = next;
        this.dirty = true;
        syncViewFromProject(selectIndex);
    }

    private void syncViewFromProject(int selectIndex) {
        syncing = true;
        try {
            Map<String, String> names = new HashMap<>();
            project.speakers().forEach(s -> names.putIfAbsent(s.id(), s.name()));
            this.speakerNames = names;

            videoTypeBox.setDisable(false);
            videoTypeBox.setValue(project.videoType());

            long unconfirmed = project.speakers().stream().filter(s -> !s.confirmed()).count();
            speakersButton.setDisable(false);
            speakersButton.setText(unconfirmed > 0 ? "화자 편집… (미확인 " + unconfirmed + ")" : "화자 편집…");

            rows.setAll(project.rows());
            table.refresh();
            if (selectIndex >= 0 && !rows.isEmpty()) {
                table.getSelectionModel().select(Math.min(selectIndex, rows.size() - 1));
            }
            hiddenPane.update(ReviewEdits.hiddenItems(project, rowsResult), speakerNames);
            updateActionButtons();
        } finally {
            syncing = false;
        }
    }

    private void updateActionButtons() {
        int idx = selectedRowIndex();
        boolean hasSelection = project != null && idx >= 0 && idx < project.rows().size();
        splitButton.setDisable(!hasSelection);
        boolean canHide = hasSelection && ReviewEdits.canHideRow(project, idx, rowsResult);
        hideButton.setDisable(!canHide);
        hideButton.setTooltip(!hasSelection || canHide
                ? null
                : new Tooltip("다른 행과 STT 구간을 공유하거나 연결된 구간이 없어 숨길 수 없습니다"));
        flagMenu.setDisable(!hasSelection);
        boolean canMerge = hasSelection && idx + 1 < project.rows().size()
                && RowSplitMerge.canMerge(project.rows().get(idx), project.rows().get(idx + 1), rowsResult);
        mergeButton.setDisable(!canMerge);
        mergeButton.setTooltip(hasSelection && idx + 1 < project.rows().size()
                && RowSplitMerge.isOutOfSttOrder(project.rows().get(idx), project.rows().get(idx + 1), rowsResult)
                ? new Tooltip(RowSplitMerge.OUT_OF_ORDER_MERGE)
                : null);
        if (hasSelection) {
            Row selected = project.rows().get(idx);
            toggleSpeakerFlagItem.setDisable(selected.kind() == RowKind.QUESTION_JA);
            clearFlagsItem.setDisable(selected.flags().isEmpty());
        }
    }

    private int selectedRowIndex() {
        return table.getSelectionModel().getSelectedIndex();
    }

    private void editSpeakers() {
        if (project == null) {
            return;
        }
        commitActiveEdit();
        SpeakerDialog.show(getScene().getWindow(), project)
                .ifPresent(updated -> applyEdit(updated, selectedRowIndex()));
    }

    private void splitSelected() {
        int idx = selectedRowIndex();
        if (project == null || idx < 0 || idx >= project.rows().size()) {
            return;
        }
        commitActiveEdit();
        RowSplitDialog.show(getScene().getWindow(), project, idx, rowsResult)
                .ifPresent(updated -> applyEdit(updated, idx));
    }

    private void mergeSelected() {
        int idx = selectedRowIndex();
        if (project == null || idx < 0 || idx + 1 >= project.rows().size()) {
            return;
        }
        commitActiveEdit();
        if (RowSplitMerge.canMerge(project.rows().get(idx), project.rows().get(idx + 1), rowsResult)) {
            applyEdit(RowSplitMerge.mergeRows(project, idx, rowsResult), idx);
        }
    }

    private void hideSelected() {
        int idx = selectedRowIndex();
        if (project == null || !ReviewEdits.canHideRow(project, idx, rowsResult)) {
            return;
        }
        commitActiveEdit();
        boolean discardEdits = false;
        if (ReviewEdits.willLoseEditsOnHide(project, idx, rowsResult)) {
            Alert confirm = new Alert(
                    Alert.AlertType.CONFIRMATION,
                    "이 행의 교정·번역·화자·종류·묶음 변경은 숨긴 뒤 되살릴 때 저장되지 않고 원래 STT 구간 기준으로 복구됩니다.\n계속 숨길까요?",
                    ButtonType.OK,
                    ButtonType.CANCEL);
            confirm.initOwner(getScene().getWindow());
            confirm.setHeaderText("편집된 행 숨기기");
            if (confirm.showAndWait().filter(ButtonType.OK::equals).isEmpty()) {
                return;
            }
            discardEdits = true;
        }
        applyEdit(ReviewEdits.hideRow(project, idx, rowsResult, discardEdits), idx);
    }

    private void restoreIgnored(HiddenItem item) {
        if (project == null || item == null) {
            return;
        }
        commitActiveEdit();
        applyEdit(ReviewEdits.restoreHiddenItem(project, item, rowsResult), selectedRowIndex());
    }

    private void toggleSelectedFlag(Flag flag) {
        int idx = selectedRowIndex();
        if (project == null || idx < 0 || idx >= project.rows().size()) {
            return;
        }
        commitActiveEdit();
        applyEdit(ReviewEdits.toggleFlag(project, idx, flag), idx);
    }

    private void clearSelectedFlags() {
        int idx = selectedRowIndex();
        if (project == null || idx < 0 || idx >= project.rows().size()) {
            return;
        }
        commitActiveEdit();
        applyEdit(ReviewEdits.clearAllFlags(project, idx), idx);
    }

    private static TableColumn<Row, String> column(String title, double width, Function<Row, String> value) {
        TableColumn<Row, String> col = new TableColumn<>(title);
        col.setPrefWidth(width);
        col.setEditable(false);
        // 정렬하면 rows 자체가 재정렬돼 저장 순서가 바뀐다.
        col.setSortable(false);
        col.setCellValueFactory(c -> new ReadOnlyStringWrapper(value.apply(c.getValue())));
        return col;
    }

    private TableColumn<Row, RowKind> kindColumn() {
        TableColumn<Row, RowKind> col = new TableColumn<>("종류");
        col.setPrefWidth(95);
        col.setSortable(false);
        col.setEditable(true);
        col.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(c.getValue().kind()));
        col.setCellFactory(c -> new ReviewCells.KindCell((idx, chosen) -> {
            if (project == null || idx < 0 || idx >= project.rows().size()) {
                return;
            }
            boolean allowDiscard = false;
            if (ReviewEdits.willLoseFieldsOnKindChange(project, idx, chosen)) {
                Alert confirm = new Alert(
                        Alert.AlertType.CONFIRMATION,
                        "일본어 질문(QUESTION_JA)으로 바꾸면 이 행의 타임라인·화자·한국어 원문이 비워집니다.\n계속 바꿀까요?",
                        ButtonType.OK,
                        ButtonType.CANCEL);
                confirm.initOwner(getScene().getWindow());
                confirm.setHeaderText("일본어 질문으로 변경");
                if (confirm.showAndWait().filter(ButtonType.OK::equals).isEmpty()) {
                    table.refresh();
                    return;
                }
                allowDiscard = true;
            }
            applyEdit(ReviewEdits.setRowKind(project, idx, chosen, rowsResult, allowDiscard), idx);
        }));
        return col;
    }

    private TableColumn<Row, String> speakerColumn() {
        TableColumn<Row, String> col = new TableColumn<>("화자");
        col.setPrefWidth(120);
        col.setSortable(false);
        col.setEditable(true);
        col.setCellValueFactory(c -> new ReadOnlyStringWrapper(
                c.getValue().speakerId() == null ? ReviewCells.UNASSIGNED_SPEAKER : c.getValue().speakerId()));
        col.setCellFactory(c -> new ReviewCells.SpeakerCell(
                () -> project == null ? List.of() : project.speakers(),
                () -> speakerNames,
                (idx, speakerId) -> {
                    if (project != null && idx >= 0 && idx < project.rows().size()) {
                        applyEdit(ReviewEdits.setRowSpeaker(project, idx, speakerId), idx);
                    }
                }));
        return col;
    }

    private TableColumn<Row, String> flagColumn() {
        TableColumn<Row, String> col = column("플래그", 150, r -> ReviewCells.formatFlags(r.flags()));
        col.setCellFactory(c -> new TableCell<>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null || item.isEmpty()) {
                    setText(null);
                    setStyle("");
                    return;
                }
                setText(item);
                Row rowItem = getTableRow() == null ? null : getTableRow().getItem();
                if (rowItem != null && rowItem.flags().contains(Flag.TEXT_UNSURE)) {
                    setStyle("-fx-text-fill: #C62828; -fx-font-weight: bold;");
                } else {
                    setStyle("-fx-text-fill: #E65100; -fx-font-weight: bold;");
                }
            }
        });
        return col;
    }

    private TableColumn<Row, String> textColumn(
            String title, double width, Function<Row, String> value, boolean koColumn) {
        TableColumn<Row, String> col = column(title, width, value);
        col.setEditable(true);
        col.setCellFactory(c -> new ReviewCells.EditCell(
                koColumn,
                cell -> activeCell = cell,
                cell -> {
                    if (activeCell == cell) {
                        activeCell = null;
                    }
                }));
        col.setOnEditCommit(e -> {
            int i = e.getTablePosition().getRow();
            if (project == null || i < 0 || i >= project.rows().size()) {
                return;
            }
            Project next = koColumn
                    ? ReviewEdits.setRowKo(project, i, e.getNewValue())
                    : ReviewEdits.setRowJa(project, i, e.getNewValue());
            applyEdit(next, i);
        });
        return col;
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
