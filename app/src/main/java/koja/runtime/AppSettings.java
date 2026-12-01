package koja.runtime;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import java.util.Objects;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 앱 전역 설정({@code <데이터 폴더>/settings.json})의 원자적 저장·로드.
 * JPMS 모듈 경로에서 리플렉션 개방 없이 동작하도록 Jackson 트리 API로 직렬화한다.
 */
public record AppSettings(String llmModel, String glossary, StageEngines engines) {
    public static final int CURRENT_VERSION = 1;
    public static final String FILE_NAME = "settings.json";
    public static final String DEFAULT_LLM_MODEL = "gemma-4-e4b";
    public static final String DEFAULT_GLOSSARY = "valorant";
    public static final String NO_GLOSSARY = "";

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    /** 단계별 엔진 위치. 외부 API 어댑터는 M6 예정(D-004). */
    public enum EngineMode {
        LOCAL,
        EXTERNAL
    }

    /** 단계별 로컬/외부 엔진 선택 골격(STT·화자 구분·구조화·번역·비전). */
    public record StageEngines(
            EngineMode stt,
            EngineMode diar,
            EngineMode structure,
            EngineMode translate,
            EngineMode vision) {
        public StageEngines {
            stt = stt == null ? EngineMode.LOCAL : stt;
            diar = diar == null ? EngineMode.LOCAL : diar;
            structure = structure == null ? EngineMode.LOCAL : structure;
            translate = translate == null ? EngineMode.LOCAL : translate;
            vision = vision == null ? EngineMode.LOCAL : vision;
        }

        public static StageEngines allLocal() {
            return new StageEngines(
                    EngineMode.LOCAL,
                    EngineMode.LOCAL,
                    EngineMode.LOCAL,
                    EngineMode.LOCAL,
                    EngineMode.LOCAL);
        }
    }

    /** 안전한 설정 로드 결과. 파일이 손상됐거나 읽지 못하면 기본값과 안내 문구를 돌려준다. */
    public record LoadResult(AppSettings settings, String warning) {
        public LoadResult {
            Objects.requireNonNull(settings, "settings");
        }

        public boolean hasWarning() {
            return warning != null && !warning.isBlank();
        }
    }

    public AppSettings {
        llmModel = llmModel == null || llmModel.isBlank() ? DEFAULT_LLM_MODEL : llmModel.trim();
        glossary = glossary == null ? NO_GLOSSARY : glossary.trim();
        engines = engines == null ? StageEngines.allLocal() : engines;
    }

    public static AppSettings defaults() {
        return new AppSettings(DEFAULT_LLM_MODEL, DEFAULT_GLOSSARY, StageEngines.allLocal());
    }

    public static Path defaultFile() {
        return AppPaths.dataDir().resolve(FILE_NAME);
    }

    /**
     * 설정 파일을 읽는다. 파일이 없으면 기본값을 돌려주고, 손상됐거나 지원하지 않는 버전이면 {@link IOException}을 던진다.
     * 알 수 없는 필드는 이후 버전 호환을 위해 무시한다.
     */
    public static AppSettings load(Path file) throws IOException {
        Objects.requireNonNull(file, "file");
        if (!Files.exists(file)) {
            return defaults();
        }
        JsonNode root;
        try (InputStream in = Files.newInputStream(file)) {
            root = MAPPER.readTree(in);
        } catch (JacksonException e) {
            throw new IOException(FILE_NAME + "을(를) 읽을 수 없습니다: " + file, e);
        }
        if (root == null || !root.isObject()) {
            throw new IOException(FILE_NAME + " 형식이 올바르지 않습니다: " + file);
        }
        JsonNode versionNode = root.get("version");
        if (versionNode != null) {
            if (!versionNode.isIntegralNumber() || versionNode.asInt() != CURRENT_VERSION) {
                throw new IOException("지원하지 않는 " + FILE_NAME + " 버전입니다: " + versionNode);
            }
        }
        String llmModel = readString(root, "llmModel", DEFAULT_LLM_MODEL);
        // glossary 항목 자체가 없으면 기본값, 명시적으로 빈 문자열("")이면 용어집 사용 안 함을 유지한다.
        String glossary;
        if (!root.has("glossary")) {
            glossary = DEFAULT_GLOSSARY;
        } else {
            JsonNode glossaryNode = root.get("glossary");
            glossary = glossaryNode != null && glossaryNode.isString() ? glossaryNode.asString().trim() : NO_GLOSSARY;
        }
        StageEngines engines = readEngines(root.get("engines"));
        return new AppSettings(llmModel, glossary, engines);
    }

    /** 설정 파일이 손상됐어도 앱 실행·처리가 멈추지 않도록 기본값으로 폴백하고 경고 문구를 남긴다. */
    public static LoadResult loadSafely(Path file) {
        try {
            return new LoadResult(load(file), null);
        } catch (IOException | RuntimeException e) {
            String message = e.getMessage() == null ? e.toString() : e.getMessage();
            return new LoadResult(defaults(), "설정 파일을 읽을 수 없어 기본값을 사용합니다: " + message);
        }
    }

    public static LoadResult loadSafely() {
        try {
            return loadSafely(defaultFile());
        } catch (RuntimeException e) {
            String message = e.getMessage() == null ? e.toString() : e.getMessage();
            return new LoadResult(defaults(), "설정 경로를 확인할 수 없어 기본값을 사용합니다: " + message);
        }
    }

    /** 임시 파일에 UTF-8로 쓰고 fsync한 뒤 원자적으로 바꿔치기한다(JsonFiles와 같은 내구성 규칙). */
    public static void save(AppSettings settings, Path file) throws IOException {
        Objects.requireNonNull(settings, "settings");
        Objects.requireNonNull(file, "file");
        Path normalized = file.toAbsolutePath().normalize();
        Path dir = normalized.getParent();
        if (dir == null) {
            throw new IOException("설정 파일의 상위 폴더가 없습니다: " + normalized);
        }
        Files.createDirectories(dir);
        Path tmp = Files.createTempFile(dir, "koja-settings", ".json.tmp");
        try {
            byte[] json;
            try {
                json = MAPPER.writerWithDefaultPrettyPrinter().writeValueAsBytes(toJson(settings));
            } catch (JacksonException e) {
                throw new IOException(FILE_NAME + "을(를) 쓸 수 없습니다: " + normalized, e);
            }
            try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
                Channels.newOutputStream(ch).write(json);
                ch.force(true);
            }
            Files.move(tmp, normalized, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    public static void saveDefault(AppSettings settings) throws IOException {
        save(settings, defaultFile());
    }

    private static ObjectNode toJson(AppSettings settings) {
        ObjectNode root = MAPPER.createObjectNode();
        root.put("version", CURRENT_VERSION);
        root.put("llmModel", settings.llmModel());
        root.put("glossary", settings.glossary());
        ObjectNode enginesNode = MAPPER.createObjectNode();
        StageEngines e = settings.engines();
        enginesNode.put("stt", e.stt().name());
        enginesNode.put("diar", e.diar().name());
        enginesNode.put("structure", e.structure().name());
        enginesNode.put("translate", e.translate().name());
        enginesNode.put("vision", e.vision().name());
        root.set("engines", enginesNode);
        return root;
    }

    private static String readString(JsonNode root, String field, String fallback) {
        JsonNode node = root.get(field);
        if (node == null || !node.isString()) {
            return fallback;
        }
        String value = node.asString().trim();
        return value.isEmpty() ? fallback : value;
    }

    private static StageEngines readEngines(JsonNode node) {
        if (node == null || !node.isObject()) {
            return StageEngines.allLocal();
        }
        return new StageEngines(
                readMode(node.get("stt")),
                readMode(node.get("diar")),
                readMode(node.get("structure")),
                readMode(node.get("translate")),
                readMode(node.get("vision")));
    }

    private static EngineMode readMode(JsonNode node) {
        if (node == null || !node.isString()) {
            return EngineMode.LOCAL;
        }
        String text = node.asString().trim().toUpperCase(Locale.ROOT);
        for (EngineMode mode : EngineMode.values()) {
            if (mode.name().equals(text)) {
                return mode;
            }
        }
        return EngineMode.LOCAL;
    }
}
