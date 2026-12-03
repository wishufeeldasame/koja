package koja.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GlossaryTest {
    @TempDir
    Path tmp;

    Path userDir() throws IOException {
        return Files.createDirectories(tmp.resolve("데이터 폴더").resolve("glossary"));
    }

    @Test
    void loadsBuiltinValorant() throws Exception {
        Glossary g = Glossary.load("valorant", null);
        assertEquals("valorant", g.id());
        assertEquals("VALORANT", g.name());
        assertTrue(g.terms().stream().anyMatch(t -> t.ko().equals("스파이크") && t.ja().equals("スパイク")));
        assertEquals(List.of("VARREL"), g.matching("바렐 상대로").stream().map(Glossary.Term::ja).toList());
    }

    @Test
    void unsetIdIsEmpty() throws Exception {
        assertSame(Glossary.EMPTY, Glossary.load(null, userDir()));
        assertSame(Glossary.EMPTY, Glossary.load(" ", userDir()));
    }

    @Test
    void userFileOverridesSameKoAndAddsTerms() throws Exception {
        Path dir = userDir();
        Files.writeString(dir.resolve("valorant.json"), """
                {"version":1,"id":"valorant","terms":[{"ko":"스파이크","ja":"SPIKE"},{"ko":"새 용어","ja":"新用語"}]}
                """, StandardCharsets.UTF_8);

        Glossary g = Glossary.load("valorant", dir);

        assertEquals("VALORANT", g.name());
        assertEquals(1, g.terms().stream().filter(t -> t.ko().equals("스파이크")).count());
        assertTrue(g.terms().stream().anyMatch(t -> t.ko().equals("스파이크") && t.ja().equals("SPIKE")));
        assertTrue(g.terms().stream().anyMatch(t -> t.ko().equals("새 용어")));
    }

    @Test
    void loadsUserOnlyGameFromKoreanPathWithSpaces() throws Exception {
        Path dir = userDir();
        Files.writeString(dir.resolve("other-game.json"), """
                {"version":1,"id":"other-game","name":"게임B","terms":[{"ko":"용어A","ja":"用語A","note":"설명"}],"extra":1}
                """, StandardCharsets.UTF_8);

        Glossary g = Glossary.load("other-game", dir);

        assertEquals("게임B", g.name());
        assertEquals(List.of(new Glossary.Term("용어A", "用語A", "설명")), g.terms());
    }

    @Test
    void rejectsBrokenOrMissingOrUnsafe() throws Exception {
        Path dir = userDir();
        Files.writeString(dir.resolve("broken.json"), "{", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("blank.json"), "{\"version\":1,\"terms\":[{\"ko\":\"가\",\"ja\":\" \"}]}",
                StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("v2.json"), "{\"version\":2,\"terms\":[]}", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("noterms.json"), "{\"version\":1,\"term\":[]}", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("bool.json"), "{\"version\":1,\"terms\":[{\"ko\":\"가\",\"ja\":false}]}",
                StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("empty.json"), "{\"version\":1,\"terms\":[]}", StandardCharsets.UTF_8);

        assertThrows(IOException.class, () -> Glossary.load("broken", dir));
        assertThrows(IOException.class, () -> Glossary.load("blank", dir));
        assertThrows(IOException.class, () -> Glossary.load("v2", dir));
        assertThrows(IOException.class, () -> Glossary.load("noterms", dir));
        assertThrows(IOException.class, () -> Glossary.load("bool", dir));
        assertEquals(List.of(), Glossary.load("empty", dir).terms());
        assertThrows(IOException.class, () -> Glossary.load("none", dir));
        // 열 수 없는 사용자 파일은 "없음"으로 보고 내장만 쓰지 않는다.
        Files.createDirectory(dir.resolve("valorant.json"));
        assertThrows(IOException.class, () -> Glossary.load("valorant", dir));
        assertThrows(IOException.class, () -> Glossary.load("../valorant", dir));
        assertThrows(IOException.class, () -> Glossary.load("Valorant", dir));
    }

    @Test
    void matchesTermsInText() throws Exception {
        Glossary g = Glossary.load("valorant", null);
        List<Glossary.Term> m = g.matching("이번에 제트로 스파이크를 막았어요");
        assertTrue(m.stream().anyMatch(t -> t.ko().equals("제트")));
        assertTrue(m.stream().anyMatch(t -> t.ko().equals("스파이크")));
        assertFalse(m.stream().anyMatch(t -> t.ko().equals("바이퍼")));
        assertEquals(List.of(), Glossary.EMPTY.matching("스파이크"));
    }
}
