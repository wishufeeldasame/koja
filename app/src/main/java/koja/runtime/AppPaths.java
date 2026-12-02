package koja.runtime;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Predicate;

/** OS별 사용자 데이터·모델 폴더와 내장 바이너리 위치(설계 3장). OS 분기는 runtime 패키지에만 둔다. */
public final class AppPaths {
    public static final String APP_DIR_NAME = "koja";
    public static final String MODELS_DIR_NAME = "models";
    /** 사용자 용어집 폴더(D-079). */
    public static final String GLOSSARY_DIR_NAME = "glossary";
    public static final String ENV_DATA_DIR = "KOJA_DATA_DIR";
    /** 설치 창에서 {@code <폴더>\app}을 고르면 데이터를 그 부모 {@code <폴더>}에 둔다(D-076). */
    public static final String WINDOWS_INSTALL_SUBDIR = "app";

    private AppPaths() {}

    public static boolean isWindows() {
        return isWindows(System.getProperty("os.name"));
    }

    static boolean isWindows(String osName) {
        return normalizeOs(osName).contains("win");
    }

    public static boolean isMac() {
        return isMac(System.getProperty("os.name"));
    }

    static boolean isMac(String osName) {
        return normalizeOs(osName).contains("mac");
    }

    /** 윈도우는 {@code .exe}를 붙이고, 맥·기타 OS는 그대로 반환한다. */
    public static String executableName(String baseName) {
        return executableName(baseName, System.getProperty("os.name"));
    }

    static String executableName(String baseName, String osName) {
        if (baseName == null || baseName.isBlank()) {
            throw new IllegalArgumentException("실행 파일 이름이 비어 있습니다");
        }
        if (isWindows(osName) && !baseName.toLowerCase(Locale.ROOT).endsWith(".exe")) {
            return baseName + ".exe";
        }
        return baseName;
    }

    /**
     * 모델·엔진을 두는 한 폴더(D-076). {@code KOJA_DATA_DIR} → 윈도우 설치판은 {@code <폴더>\app} 설치의 부모
     * {@code <폴더>}(쓸 수 있을 때) → OS 기본 폴더(Win {@code %LOCALAPPDATA%\koja}, Mac {@code ~/Library/Application Support/koja}) 순서.
     */
    public static Path dataDir() {
        Path dir = cachedDataDir;
        if (dir == null) {
            // 설치 폴더 쓰기 검사는 파일을 만들어 보므로 한 번만 한다. 잘못된 KOJA_DATA_DIR은 캐시하지 않고 매번 알린다.
            dir = dataDir(System.getenv(ENV_DATA_DIR), System.getProperty("jpackage.app-path"),
                    System.getProperty("os.name"), System.getenv("LOCALAPPDATA"), System.getenv("XDG_DATA_HOME"),
                    System.getProperty("user.home"), AppPaths::isWritableDirectory);
            cachedDataDir = dir;
        }
        return dir;
    }

    private static volatile Path cachedDataDir;

    static Path dataDir(String override, String appPath, String osName, String localAppData, String xdgDataHome,
            String userHome, Predicate<Path> writable) {
        if (override != null && !override.isBlank()) {
            Path dir;
            try {
                dir = Path.of(override.trim()).toAbsolutePath().normalize();
            } catch (InvalidPathException e) {
                throw new IllegalStateException("환경 변수 " + ENV_DATA_DIR + "의 경로가 잘못됐습니다: " + override
                        + " (따옴표 없이 폴더 경로만 적으세요)", e);
            }
            Path installDir = windowsInstallDir(appPath, osName);
            if (installDir != null && overlaps(dir, installDir)) {
                throw new IllegalStateException("환경 변수 " + ENV_DATA_DIR + "가 설치 폴더 안을 가리킵니다: " + dir
                        + "\n설치 폴더는 제거·업그레이드 때 통째로 지워지므로 그 밖의 폴더를 지정하세요.");
            }
            return dir;
        }
        Path fallback = dataDir(osName, localAppData, xdgDataHome, userHome);
        Path installDir = windowsInstallDir(appPath, osName);
        if (installDir == null) {
            return fallback;
        }
        // jpackage .msi는 제거·업그레이드 때 설치 폴더를 통째로 지운다(RemoveFolderEx). 받은 파일은 설치 폴더 밖에 둔다.
        // 설치 창에서 F:\koja\app을 고르면 부모 F:\koja에 앱과 함께 모은다. 기본 설치(%LOCALAPPDATA%\koja-app)는 OS 기본 폴더.
        Path parent = installDir.getParent();
        if (parent != null && installDir.getFileName().toString().equalsIgnoreCase(WINDOWS_INSTALL_SUBDIR)
                && writable.test(parent)) {
            return parent;
        }
        // 설치 폴더를 %LOCALAPPDATA%\koja(또는 그 models·engines·glossary)로 골랐으면 기본 폴더도 지워질 자리라 옆 폴더를 쓴다.
        if (!overlaps(fallback, installDir)) {
            return fallback;
        }
        Path sibling = installDir.resolveSibling(APP_DIR_NAME + "-data");
        if (overlaps(sibling, installDir)) {
            throw new IllegalStateException("설치 폴더와 겹치지 않는 데이터 폴더를 정할 수 없습니다: " + installDir
                    + "\n환경 변수 " + ENV_DATA_DIR + "로 설치 폴더 밖의 폴더를 지정하세요.");
        }
        return sibling;
    }

    /** 데이터 폴더나 그 models·engines·glossary가 설치 폴더 안에 있으면(또는 설치 폴더가 그 안에 있으면) 제거·업그레이드 때 지워진다. */
    static boolean overlaps(Path dataDir, Path installDir) {
        return dataDir.startsWith(installDir) || installDir.startsWith(dataDir.resolve(MODELS_DIR_NAME))
                || installDir.startsWith(dataDir.resolve(EngineStore.DIR_NAME))
                || installDir.startsWith(dataDir.resolve(GLOSSARY_DIR_NAME));
    }

    /** 윈도우 설치판의 설치 폴더(실행 파일 폴더). 설치판이 아니거나 윈도우가 아니면 null. */
    private static Path windowsInstallDir(String appPath, String osName) {
        if (!isWindows(osName) || appPath == null || appPath.isBlank()) {
            return null;
        }
        return Path.of(appPath).toAbsolutePath().normalize().getParent();
    }

    /** 윈도우 ACL·읽기 전용 매체는 {@link Files#isWritable}이 맞지 않을 수 있어 파일을 실제로 만들어 본다. */
    static boolean isWritableDirectory(Path dir) {
        try {
            Path probe = Files.createTempFile(dir, ".koja-write-", ".tmp");
            Files.delete(probe);
            return true;
        } catch (IOException | SecurityException | UnsupportedOperationException e) {
            return false;
        }
    }

    static Path dataDir(String osName, String localAppData, String xdgDataHome, String userHome) {
        if (isWindows(osName)) {
            if (localAppData != null && !localAppData.isBlank()) {
                return Path.of(localAppData).resolve(APP_DIR_NAME);
            }
            return requireUserHome(userHome).resolve("AppData").resolve("Local").resolve(APP_DIR_NAME);
        }
        if (isMac(osName)) {
            return requireUserHome(userHome)
                    .resolve("Library")
                    .resolve("Application Support")
                    .resolve(APP_DIR_NAME);
        }
        if (xdgDataHome != null && !xdgDataHome.isBlank()) {
            return Path.of(xdgDataHome).resolve(APP_DIR_NAME);
        }
        return requireUserHome(userHome).resolve(".local").resolve("share").resolve(APP_DIR_NAME);
    }

    /**
     * 처리(GPU 단계) 잠금 파일. 데이터 폴더와 달리 {@code KOJA_DATA_DIR}·설치 폴더와 무관한 OS 기본 폴더에 둬서
     * 설치판과 개발 실행, 다른 데이터 폴더를 쓰는 두 인스턴스도 같은 잠금을 잡는다(절대 규칙 5).
     */
    public static Path pipelineLockFile() {
        return osDefaultDataDir().resolve("pipeline.lock");
    }

    /**
     * 프로젝트 파일별 쓰기 잠금 파일. 프로젝트 폴더에 임시·잠금 파일을 남기지 않고 OS 기본 데이터 폴더의 {@code locks/}에 둔다.
     * 설치판·개발 실행·서로 다른 {@code KOJA_DATA_DIR} 인스턴스도 같은 프로젝트에 대해 같은 잠금 파일을 공유한다.
     */
    public static Path projectLockFile(Path projectFile) {
        return osDefaultDataDir().resolve("locks").resolve(projectLockKey(projectFile, System.getProperty("os.name")) + ".lock");
    }

    static String projectLockKey(Path projectFile, String osName) {
        Path canonical = canonicalPath(projectFile);
        String key = isWindows(osName) ? canonical.toString().toLowerCase(Locale.ROOT) : canonical.toString();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 알고리즘을 찾을 수 없습니다", e);
        }
    }

    private static Path canonicalPath(Path projectFile) {
        Path abs = projectFile.toAbsolutePath().normalize();
        try {
            return abs.toRealPath();
        } catch (IOException e) {
            Path parent = abs.getParent();
            if (parent != null) {
                try {
                    return parent.toRealPath().resolve(abs.getFileName());
                } catch (IOException ignored) {
                    // 부모 폴더가 아직 없으면 정규화 경로를 그대로 쓴다.
                }
            }
            return abs;
        }
    }

    private static Path osDefaultDataDir() {
        return dataDir(System.getProperty("os.name"), System.getenv("LOCALAPPDATA"), System.getenv("XDG_DATA_HOME"),
                System.getProperty("user.home"));
    }

    /** 모델 저장 폴더: {@code <데이터 폴더>/models}. */
    public static Path modelsDir() {
        return dataDir().resolve(MODELS_DIR_NAME);
    }

    /** 받은 엔진 폴더: {@code <데이터 폴더>/engines} (윈도우만 쓴다, D-077). */
    public static Path enginesDir() {
        return dataDir().resolve(EngineStore.DIR_NAME);
    }

    static Path modelsDir(String osName, String localAppData, String xdgDataHome, String userHome) {
        return dataDir(osName, localAppData, xdgDataHome, userHome).resolve(MODELS_DIR_NAME);
    }

    /**
     * jpackage {@code --app-content}로 번들된 폴더를 찾는다.
     * 맥은 {@code Contents/<dirName>}, 윈도우는 {@code <설치 폴더>/<dirName>}.
     */
    public static Optional<Path> bundledDirectory(String dirName) {
        return bundledDirectory(
                System.getProperty("jpackage.app-path"),
                dirName,
                System.getProperty("os.name"));
    }

    static Optional<Path> bundledDirectory(String appPath, String dirName, String osName) {
        if (dirName == null || dirName.isBlank()) {
            throw new IllegalArgumentException("번들 폴더 이름이 비어 있습니다");
        }
        if (appPath == null || appPath.isBlank()) {
            return Optional.empty();
        }
        Path launcherDir = Path.of(appPath).toAbsolutePath().getParent();
        if (launcherDir == null) {
            return Optional.empty();
        }
        Path candidate = isMac(osName)
                ? launcherDir.resolveSibling(dirName)
                : launcherDir.resolve(dirName);
        return Files.isDirectory(candidate) ? Optional.of(candidate) : Optional.empty();
    }

    /**
     * jpackage {@code --app-content}로 번들된 실행 파일을 찾는다.
     * 맥은 {@code Contents/<dirName>/<baseName>}, 윈도우는 {@code <설치 폴더>/<dirName>/<baseName>.exe}.
     */
    public static Optional<Path> bundledExecutable(String dirName, String baseName) {
        return bundledExecutable(
                System.getProperty("jpackage.app-path"),
                dirName,
                baseName,
                System.getProperty("os.name"));
    }

    static Optional<Path> bundledExecutable(String appPath, String dirName, String baseName, String osName) {
        String exeName = executableName(baseName, osName);
        return bundledDirectory(appPath, dirName, osName)
                .map(dir -> dir.resolve(exeName))
                .filter(Files::isRegularFile);
    }

    private static Path requireUserHome(String userHome) {
        if (userHome == null || userHome.isBlank()) {
            throw new IllegalStateException("사용자 홈 디렉터리(user.home)를 알 수 없습니다");
        }
        return Path.of(userHome);
    }

    private static String normalizeOs(String osName) {
        return osName == null ? "" : osName.toLowerCase(Locale.ROOT);
    }
}
