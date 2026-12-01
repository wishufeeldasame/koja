package koja.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 게임별 용어집(D-012, D-079). 내장 리소스 {@code /glossary/<id>.json}에 사용자 폴더 {@code <id>.json}을 덧씌운다.
 * 같은 {@code ko}는 사용자 항목이 이긴다. 형식은 docs/설계.md 5장.
 */
public record Glossary(int version, String id, String name, List<Term> terms) {
    public static final int CURRENT_VERSION = 1;
    public static final Glossary EMPTY = new Glossary(CURRENT_VERSION, null, null, List.of());

    // project.json의 값으로 파일 경로를 만들므로 폴더 밖을 가리키지 못하게 한다.
    private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9_-]{0,63}");

    /** ko는 원문에 나오는 표기, ja는 번역에 쓸 표기. note는 사람이 보는 설명(프롬프트에는 넣지 않는다). */
    public record Term(String ko, String ja, String note) {}

    public Glossary {
        terms = terms == null ? List.of() : List.copyOf(terms);
    }

    /**
     * id가 비면 빈 용어집. 내장·사용자 파일이 모두 없거나 형식이 틀리면 IOException.
     * userDir이 null이면 내장만 본다.
     */
    public static Glossary load(String id, Path userDir) throws IOException {
        if (id == null || id.isBlank()) {
            return EMPTY;
        }
        if (!ID.matcher(id).matches()) {
            throw new IOException("용어집 id가 잘못됐습니다(영문 소문자·숫자·-·_): " + id);
        }
        Glossary builtin = null;
        InputStream in = Glossary.class.getResourceAsStream("/glossary/" + id + ".json");
        if (in != null) {
            builtin = checked(JsonFiles.read(in, "내장 용어집 " + id + ".json", Glossary.class), "내장 용어집 " + id);
        }
        Path file = userDir == null ? null : userDir.resolve(id + ".json");
        Glossary user = file != null && Files.isRegularFile(file) ? checked(JsonFiles.read(file, Glossary.class), file.toString())
                : null;
        if (builtin == null && user == null) {
            throw new IOException("용어집을 찾을 수 없습니다: " + id);
        }
        Map<String, Term> merged = new LinkedHashMap<>();
        for (Glossary g : new Glossary[] { builtin, user }) {
            if (g != null) {
                g.terms().forEach(t -> merged.put(t.ko(), t));
            }
        }
        String name = user != null && user.name() != null ? user.name() : builtin != null ? builtin.name() : null;
        return new Glossary(CURRENT_VERSION, id, name, List.copyOf(merged.values()));
    }

    /** text에 ko 표기가 그대로 들어 있는 항목(프롬프트에는 이 배치에 나온 용어만 넣는다). */
    public List<Term> matching(String text) {
        List<Term> out = new ArrayList<>();
        for (Term t : terms) {
            if (text.contains(t.ko())) {
                out.add(t);
            }
        }
        return out;
    }

    private static Glossary checked(Glossary g, String where) throws IOException {
        if (g == null || g.version() != CURRENT_VERSION) {
            throw new IOException(where + ": version이 " + CURRENT_VERSION + "이 아닙니다");
        }
        for (Term t : g.terms()) {
            if (t == null || t.ko() == null || t.ko().isBlank() || t.ja() == null || t.ja().isBlank()) {
                throw new IOException(where + ": 용어 항목에 ko·ja가 비었습니다");
            }
        }
        return g;
    }
}
