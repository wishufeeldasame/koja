package koja.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** project.json 읽기·쓰기와 낙관적 저장 충돌 감지. 원자적 저장은 JsonFiles, 프로젝트 쓰기 잠금은 koja.runtime.ProjectLock. */
public final class ProjectStore {
    /** project.json 스냅샷과 디스크 바이트 지문(저장 충돌 감지용, project.json 스키마는 바꾸지 않는다). */
    public record Loaded(Project project, String sha256) {}

    /** 읽은 뒤 다른 창·작업이 project.json을 바꿔 저장이 충돌했을 때 던진다. */
    public static final class ConflictException extends IOException {
        public ConflictException(String message) {
            super(message);
        }
    }

    private ProjectStore() {}

    public static Project load(Path file) throws IOException {
        return loadWithStamp(file).project();
    }

    /** 파일 바이트를 한 번 읽어 Project와 SHA-256 지문을 함께 돌려준다. */
    public static Loaded loadWithStamp(Path file) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        Project project = JsonFiles.readBytes(bytes, file, Project.class);
        validate(project, file);
        return new Loaded(project, sha256(bytes));
    }

    /** 읽을 때와 쓸 때 같은 규칙을 쓴다. 다시 못 읽을 파일로 기존 저장본을 덮지 않기 위해서다. */
    private static void validate(Project project, Path file) throws IOException {
        if (project == null) {
            throw new IOException("project.json이 비어 있습니다: " + file);
        }
        if (project.version() != Project.CURRENT_VERSION) {
            throw new IOException("지원하지 않는 project.json 버전 " + project.version() + ": " + file);
        }
        if (project.source() == null || project.source().path() == null || project.source().path().isBlank()
                || project.speakers() == null || project.sttSegments() == null || project.rows() == null) {
            throw new IOException("project.json에 필수 항목(source.path, speakers, sttSegments, rows)이 없습니다: " + file);
        }
    }

    public static void save(Project project, Path file) throws IOException {
        saveReturningStamp(project, file);
    }

    /** project.json을 원자적으로 저장하고 기록한 바이트의 SHA-256 지문을 돌려준다. */
    public static String saveReturningStamp(Project project, Path file) throws IOException {
        validate(project, file);
        return sha256(JsonFiles.writeBytes(project, file));
    }

    /** 디스크의 project.json이 읽었을 때의 지문과 같은지 확인한다. 달라졌거나 사라졌으면 {@link ConflictException}. */
    public static void verifyUnchanged(Path file, String expectedSha256) throws IOException {
        if (expectedSha256 == null || expectedSha256.isBlank()) {
            throw new ConflictException("project.json의 이전 저장 기준을 확인할 수 없습니다. 프로젝트를 다시 열어 확인하세요.");
        }
        byte[] current;
        try {
            current = Files.readAllBytes(file);
        } catch (NoSuchFileException e) {
            throw new ConflictException("project.json이 삭제되거나 이동되어 저장할 수 없습니다: " + file);
        }
        if (!expectedSha256.equals(sha256(current))) {
            throw new ConflictException("다른 창이나 작업에서 project.json이 변경되어 저장할 수 없습니다. 프로젝트를 다시 열어 최신 내용을 확인하세요.");
        }
    }

    /**
     * 디스크의 project.json이 {@code expectedSha256}과 같을 때만 원자적으로 저장하고 새 지문을 돌려준다.
     * 호출자는 같은 프로젝트에 대한 쓰기 잠금({@code koja.runtime.ProjectLock}) 안에서 불러야 한다.
     */
    public static String saveIfUnchanged(Project project, Path file, String expectedSha256) throws IOException {
        validate(project, file);
        verifyUnchanged(file, expectedSha256);
        return sha256(JsonFiles.writeBytes(project, file));
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 알고리즘을 찾을 수 없습니다", e);
        }
    }
}
