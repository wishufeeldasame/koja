package koja.ui;

import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import javafx.scene.control.ComboBox;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableRow;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.util.StringConverter;
import koja.core.Project.Flag;
import koja.core.Project.Row;
import koja.core.Project.RowKind;
import koja.core.Project.Speaker;
import koja.core.Project.VideoType;

/** 검수 표의 셀 편집기와 시각 강조·라벨 도우미. */
final class ReviewCells {
    static final String UNASSIGNED_SPEAKER = "";

    private ReviewCells() {}

    static void applyRowStyle(TableRow<Row> row, Row item, boolean empty) {
        if (empty || item == null) {
            row.setStyle("");
            return;
        }
        if (row.isSelected()) {
            // 선택 행은 기본 선택 배경을 유지해 글자 가독성을 지키고 왼쪽 테두리로만 구분한다.
            String border = accentColor(item);
            row.setStyle(border == null ? "" : "-fx-border-color: transparent transparent transparent " + border
                    + "; -fx-border-width: 0 0 0 4;");
            return;
        }
        if (item.kind() == RowKind.QUESTION_JA) {
            row.setStyle("-fx-background-color: #FFF3B0;");
        } else if (item.kind() == RowKind.QUESTION_KO) {
            row.setStyle("-fx-background-color: #FFF9C4;");
        } else if (item.flags().contains(Flag.TEXT_UNSURE)) {
            row.setStyle("-fx-background-color: #FFEBEE;");
        } else if (item.flags().contains(Flag.SPEAKER_UNSURE)) {
            row.setStyle("-fx-background-color: #FFF3E0;");
        } else {
            row.setStyle("");
        }
    }

    private static String accentColor(Row item) {
        if (item.flags().contains(Flag.TEXT_UNSURE)) {
            return "#E53935";
        }
        if (item.flags().contains(Flag.SPEAKER_UNSURE)) {
            return "#FB8C00";
        }
        if (item.kind() == RowKind.QUESTION_JA || item.kind() == RowKind.QUESTION_KO) {
            return "#F9A825";
        }
        return null;
    }

    static String rowKindLabel(RowKind kind) {
        if (kind == null) {
            return "";
        }
        return switch (kind) {
            case LINE -> "대사";
            case QUESTION_KO -> "질문(한)";
            case QUESTION_JA -> "질문(일)";
        };
    }

    static String videoTypeLabel(VideoType type) {
        if (type == null) {
            return "자동 판별";
        }
        return switch (type) {
            case INTERVIEW_JA -> "인터뷰 (일본어 질문)";
            case INTERVIEW_KO -> "인터뷰 (한국어 질문)";
            case FREE -> "자유 발언";
            case MIXED -> "혼합";
        };
    }

    static String formatFlags(List<Flag> flags) {
        if (flags == null || flags.isEmpty()) {
            return "";
        }
        return flags.stream().map(f -> switch (f) {
            case SPEAKER_UNSURE -> "화자 확인";
            case TEXT_UNSURE -> "내용 확인";
        }).collect(Collectors.joining(", "));
    }

    /** 행 종류를 드롭다운으로 변경하는 셀. */
    static final class KindCell extends TableCell<Row, RowKind> {
        private final ComboBox<RowKind> box = new ComboBox<>();
        private boolean updating;

        KindCell(BiConsumer<Integer, RowKind> onCommit) {
            box.getItems().addAll(RowKind.values());
            box.setConverter(new StringConverter<>() {
                @Override
                public String toString(RowKind k) {
                    return rowKindLabel(k);
                }

                @Override
                public RowKind fromString(String s) {
                    return null;
                }
            });
            box.setOnAction(e -> {
                if (updating || !isEditing()) {
                    return;
                }
                RowKind chosen = box.getValue();
                int idx = getIndex();
                commitEdit(chosen);
                if (chosen != null) {
                    onCommit.accept(idx, chosen);
                }
            });
        }

        @Override
        public void startEdit() {
            if (isEmpty()) {
                return;
            }
            super.startEdit();
            if (isEditing()) {
                updating = true;
                try {
                    box.setValue(getItem());
                } finally {
                    updating = false;
                }
                setText(null);
                setGraphic(box);
                box.requestFocus();
                box.show();
            }
        }

        @Override
        public void cancelEdit() {
            super.cancelEdit();
            setGraphic(null);
            setText(rowKindLabel(getItem()));
        }

        @Override
        protected void updateItem(RowKind item, boolean empty) {
            super.updateItem(item, empty);
            if (empty || item == null) {
                setGraphic(null);
                setText(null);
            } else if (isEditing()) {
                setGraphic(box);
                setText(null);
            } else {
                setGraphic(null);
                setText(rowKindLabel(item));
            }
        }
    }

    /** 화자를 드롭다운으로 변경하는 셀. QUESTION_JA 행은 비워 두고 편집을 막는다. */
    static final class SpeakerCell extends TableCell<Row, String> {
        private final ComboBox<String> box = new ComboBox<>();
        private final Supplier<List<Speaker>> speakersSupplier;
        private final Supplier<Map<String, String>> namesSupplier;
        private boolean updating;

        SpeakerCell(
                Supplier<List<Speaker>> speakersSupplier,
                Supplier<Map<String, String>> namesSupplier,
                BiConsumer<Integer, String> onCommit) {
            this.speakersSupplier = speakersSupplier;
            this.namesSupplier = namesSupplier;
            box.setConverter(new StringConverter<>() {
                @Override
                public String toString(String id) {
                    return id == null || id.isEmpty() ? "(미배정)" : namesSupplier.get().getOrDefault(id, id);
                }

                @Override
                public String fromString(String s) {
                    return null;
                }
            });
            box.setOnAction(e -> {
                if (updating || !isEditing()) {
                    return;
                }
                String chosen = box.getValue();
                int idx = getIndex();
                commitEdit(chosen == null ? UNASSIGNED_SPEAKER : chosen);
                String nextSpeaker = chosen == null || chosen.isEmpty() ? null : chosen;
                onCommit.accept(idx, nextSpeaker);
            });
        }

        @Override
        public void startEdit() {
            Row row = getTableRow() == null ? null : getTableRow().getItem();
            if (isEmpty() || row == null || row.kind() == RowKind.QUESTION_JA) {
                return;
            }
            super.startEdit();
            if (isEditing()) {
                updating = true;
                try {
                    box.getItems().clear();
                    box.getItems().add(UNASSIGNED_SPEAKER);
                    for (Speaker s : speakersSupplier.get()) {
                        box.getItems().add(s.id());
                    }
                    box.setValue(row.speakerId() == null ? UNASSIGNED_SPEAKER : row.speakerId());
                } finally {
                    updating = false;
                }
                setText(null);
                setGraphic(box);
                box.requestFocus();
                box.show();
            }
        }

        @Override
        public void cancelEdit() {
            super.cancelEdit();
            showLabel();
        }

        @Override
        protected void updateItem(String item, boolean empty) {
            super.updateItem(item, empty);
            if (empty) {
                setGraphic(null);
                setText(null);
            } else if (isEditing()) {
                setGraphic(box);
                setText(null);
            } else {
                showLabel();
            }
        }

        private void showLabel() {
            setGraphic(null);
            Row row = getTableRow() == null ? null : getTableRow().getItem();
            if (isEmpty() || row == null || row.kind() == RowKind.QUESTION_JA || row.speakerId() == null) {
                setText("");
            } else {
                setText(namesSupplier.get().getOrDefault(row.speakerId(), row.speakerId()));
            }
        }
    }

    /** TextFieldTableCell은 Enter 없이 저장하면 입력이 빠진다. 편집 중인 셀을 알려 commitActiveEdit에서 확정한다. */
    static final class EditCell extends TableCell<Row, String> {
        private final TextField field = new TextField();
        private final boolean koColumn;
        private final Consumer<EditCell> onStart;
        private final Consumer<EditCell> onEnd;

        EditCell(boolean koColumn, Consumer<EditCell> onStart, Consumer<EditCell> onEnd) {
            this.koColumn = koColumn;
            this.onStart = onStart;
            this.onEnd = onEnd;
            field.setOnAction(e -> commitEdit(field.getText()));
            field.setOnKeyPressed(e -> {
                if (e.getCode() == KeyCode.ESCAPE) {
                    cancelEdit();
                }
            });
            field.focusedProperty().addListener((obs, was, focused) -> {
                if (!focused && isEditing()) {
                    commitEdit(field.getText());
                }
            });
        }

        void commitCurrentText() {
            if (isEditing()) {
                commitEdit(field.getText());
            }
        }

        @Override
        public void startEdit() {
            Row row = getTableRow() == null ? null : getTableRow().getItem();
            if (koColumn && row != null && row.kind() == RowKind.QUESTION_JA) {
                return;
            }
            super.startEdit();
            if (isEditing()) {
                onStart.accept(this);
                field.setText(getItem() == null ? "" : getItem());
                setText(null);
                setGraphic(field);
                field.requestFocus();
                field.selectAll();
            }
        }

        @Override
        public void cancelEdit() {
            super.cancelEdit();
            showText();
        }

        @Override
        public void commitEdit(String value) {
            super.commitEdit(value);
            showText();
        }

        @Override
        protected void updateItem(String item, boolean empty) {
            super.updateItem(item, empty);
            if (isEditing()) {
                field.setText(item == null ? "" : item);
            } else {
                showText();
            }
        }

        private void showText() {
            onEnd.accept(this);
            setGraphic(null);
            setText(isEmpty() ? null : getItem());
        }
    }
}
