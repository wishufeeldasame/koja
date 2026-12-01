package koja.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import koja.runtime.AppSettings.EngineMode;
import koja.runtime.AppSettings.LoadResult;
import koja.runtime.AppSettings.StageEngines;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AppSettingsTest {
    @TempDir
    Path tmp;

    @Test
    void returnsDefaultsWhenFileMissing() throws IOException {
        Path file = tmp.resolve("settings.json");

        AppSettings loaded = AppSettings.load(file);

        assertEquals(AppSettings.defaults(), loaded);
        assertEquals(AppSettings.DEFAULT_LLM_MODEL, loaded.llmModel());
        assertEquals(AppSettings.DEFAULT_GLOSSARY, loaded.glossary());
        assertEquals(StageEngines.allLocal(), loaded.engines());
    }

    @Test
    void roundTripInKoreanPathWithSpacesAndNoLeftoverTempFiles() throws IOException {
        Path file = tmp.resolve("한글 설정 폴더").resolve("settings.json");
        AppSettings original = new AppSettings(
                "gemma-4-26b-a4b",
                "",
                new StageEngines(
                        EngineMode.LOCAL,
                        EngineMode.LOCAL,
                        EngineMode.LOCAL,
                        EngineMode.EXTERNAL,
                        EngineMode.LOCAL));

        AppSettings.save(original, file);
        AppSettings loaded = AppSettings.load(file);

        assertEquals(original, loaded);
        try (Stream<Path> files = Files.list(file.getParent())) {
            assertEquals(List.of(file), files.toList(), "임시 파일이 남으면 안 된다");
        }
        String json = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(json.contains("gemma-4-26b-a4b"), json);
    }

    @Test
    void toleratesUnknownFieldsAndMissingOptionalFields() throws IOException {
        Path file = tmp.resolve("settings.json");
        Files.writeString(file, """
                {
                  "version": 1,
                  "llmModel": "gemma-4-26b-a4b",
                  "futureField": {"nested": true},
                  "engines": {
                    "translate": "external",
                    "stt": "UNKNOWN_MODE",
                    "extraStage": "LOCAL"
                  }
                }
                """, StandardCharsets.UTF_8);

        AppSettings loaded = AppSettings.load(file);

        assertEquals("gemma-4-26b-a4b", loaded.llmModel());
        assertEquals(AppSettings.DEFAULT_GLOSSARY, loaded.glossary());
        assertEquals(EngineMode.LOCAL, loaded.engines().stt());
        assertEquals(EngineMode.EXTERNAL, loaded.engines().translate());
    }

    @Test
    void distinguishesExplicitEmptyGlossaryFromMissingGlossary() throws IOException {
        Path file = tmp.resolve("settings.json");
        Files.writeString(file, """
                {"version": 1, "glossary": ""}
                """, StandardCharsets.UTF_8);

        AppSettings loaded = AppSettings.load(file);

        assertEquals("", loaded.glossary());
    }

    @Test
    void rejectsCorruptJsonNonObjectAndUnsupportedVersion() throws IOException {
        Path file = tmp.resolve("settings.json");
        for (String content : List.of(
                "{broken",
                "null",
                "[]",
                "{\"version\": 2}",
                "{\"version\": 1.5}")) {
            Files.writeString(file, content, StandardCharsets.UTF_8);
            assertThrows(IOException.class, () -> AppSettings.load(file), content);
            LoadResult safe = AppSettings.loadSafely(file);
            assertEquals(AppSettings.defaults(), safe.settings());
            assertTrue(safe.hasWarning(), content);
        }
    }

    @Test
    void loadSafelyHasNoWarningForValidOrMissingFile() throws IOException {
        Path file = tmp.resolve("settings.json");
        LoadResult missing = AppSettings.loadSafely(file);
        assertFalse(missing.hasWarning());
        assertNull(missing.warning());
        assertEquals(AppSettings.defaults(), missing.settings());

        AppSettings custom = new AppSettings("gemma-4-26b-a4b", "valorant", StageEngines.allLocal());
        AppSettings.save(custom, file);
        LoadResult valid = AppSettings.loadSafely(file);
        assertFalse(valid.hasWarning());
        assertEquals(custom, valid.settings());
    }
}
