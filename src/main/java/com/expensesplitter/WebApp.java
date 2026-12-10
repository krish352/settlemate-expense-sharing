package com.expensesplitter;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

/** HTTP and JSON layer for the browser-based SettleMate interface. */
public final class WebApp {
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final int MAX_BODY_BYTES = 1_000_000;
    private final ExpenseSplitter book;
    private final HttpServer server;
    private final Path webRoot;
    private final String appPassword;
    private final Map<String, Instant> sessions = new ConcurrentHashMap<>();

    private WebApp(ExpenseSplitter book, String host, int port, Path webRoot) throws IOException {
        this.book = book;
        this.webRoot = webRoot.toAbsolutePath().normalize();
        this.appPassword = System.getenv("APP_PASSWORD");
        if (Boolean.parseBoolean(System.getenv().getOrDefault("REQUIRE_APP_PASSWORD", "false")) && (appPassword == null || appPassword.length() < 12)) {
            throw new IllegalStateException("Set APP_PASSWORD to a secret with at least 12 characters before deploying publicly.");
        }
        server = HttpServer.create(new InetSocketAddress(host, port), 0);
        server.createContext("/", this::handle);
        server.setExecutor(Executors.newFixedThreadPool(Math.max(4, Runtime.getRuntime().availableProcessors())));
    }

    public static void main(String[] args) {
        String defaultFile = Path.of(System.getProperty("user.home"), ".expense-splitter", "data.bin").toString();
        Path dataPath = Path.of(System.getenv().getOrDefault("DATA_FILE", args.length > 0 ? args[0] : defaultFile));
        Path assets = Path.of(System.getenv().getOrDefault("WEB_DIR", "src/main/resources/web"));
        int port = parsePort(System.getenv().getOrDefault("PORT", "8080"));
        String host = System.getenv().getOrDefault("HOST", "127.0.0.1");
        try {
            ExpenseSplitter book = new ExpenseSplitter(dataPath);
            WebApp app = new WebApp(book, host, port, assets);
            app.server.start();
            System.out.printf("SettleMate website is running at http://localhost:%d%n", port);
            System.out.println("Expense data file: " + dataPath.toAbsolutePath());
        } catch (IOException | IllegalStateException e) {
            System.err.println("Could not start SettleMate: " + e.getMessage());
            System.exit(1);
        }
    }

    private static int parsePort(String value) {
        try { int port = Integer.parseInt(value); return port > 0 && port < 65536 ? port : 8080; }
        catch (NumberFormatException e) { return 8080; }
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            if (path.equals("/api/health") && method.equals("GET")) { json(exchange, 200, Map.of("ok", true, "app", "settlemate")); return; }
            if (path.equals("/api/config") && method.equals("GET")) { json(exchange, 200, Map.of("authEnabled", appPassword != null && !appPassword.isBlank())); return; }
            if (path.equals("/api/login") && method.equals("POST")) { login(exchange); return; }
            if (path.startsWith("/api/")) {
                if (!authorized(exchange)) { json(exchange, 401, Map.of("error", "Your session expired. Sign in again.")); return; }
                api(exchange, path, method);
                return;
            }
            serveAsset(exchange, path);
        } catch (BadRequest e) {
            json(exchange, e.status, Map.of("error", e.getMessage()));
        } catch (IllegalArgumentException e) {
            json(exchange, 400, Map.of("error", safeMessage(e)));
        } catch (Exception e) {
            e.printStackTrace(System.err);
            json(exchange, 500, Map.of("error", "Something went wrong. Please retry."));
        } finally {
            exchange.close();
        }
    }

    private void login(HttpExchange exchange) throws IOException {
        Map<String, Object> body = readBody(exchange);
        String password = string(body.get("password"));
        if (appPassword == null || appPassword.isBlank()) { json(exchange, 200, Map.of("token", "local")); return; }
        if (password == null || !MessageDigest.isEqual(password.getBytes(StandardCharsets.UTF_8), appPassword.getBytes(StandardCharsets.UTF_8))) {
            json(exchange, 401, Map.of("error", "That password did not match.")); return;
        }
        byte[] random = new byte[32]; new SecureRandom().nextBytes(random);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        sessions.put(token, Instant.now().plusSeconds(43_200));
        json(exchange, 200, Map.of("token", token));
    }

    private boolean authorized(HttpExchange exchange) {
        if (appPassword == null || appPassword.isBlank()) return true;
        String header = exchange.getRequestHeaders().getFirst("Authorization");
        if (header == null || !header.startsWith("Bearer ")) return false;
        String token = header.substring("Bearer ".length());
        Instant expires = sessions.get(token);
        if (expires == null) return false;
        if (expires.isBefore(Instant.now())) { sessions.remove(token); return false; }
        return true;
    }

    private void api(HttpExchange exchange, String path, String method) throws IOException {
        if (path.equals("/api/state") && method.equals("GET")) {
            synchronized (book.groups) { json(exchange, 200, state()); }
            return;
        }
        if (path.equals("/api/groups") && method.equals("POST")) { createGroup(exchange); return; }
        String[] parts = path.substring(1).split("/");
        if (parts.length < 3 || !parts[0].equals("api") || !parts[1].equals("groups")) throw new BadRequest(404, "That route was not found.");
        ExpenseSplitter.ExpenseGroup group = group(decode(parts[2]));
        if (parts.length == 4 && parts[3].equals("members") && method.equals("POST")) { addMember(exchange, group); return; }
        if (parts.length == 4 && parts[3].equals("expenses") && method.equals("POST")) { addExpense(exchange, group); return; }
        if (parts.length == 4 && parts[3].equals("payments") && method.equals("POST")) { addPayment(exchange, group); return; }
        throw new BadRequest(404, "That route was not found.");
    }

    private void createGroup(HttpExchange exchange) throws IOException {
        Map<String, Object> body = readBody(exchange);
        String name = requiredText(body, "name", 80);
        synchronized (book.groups) {
            ExpenseSplitter.ExpenseGroup group = new ExpenseSplitter.ExpenseGroup(UUID.randomUUID().toString(), name);
            book.groups.add(group);
            try { book.persist(); }
            catch (IOException e) { book.groups.remove(group); throw e; }
            json(exchange, 201, Map.of("group", groupJson(group)));
        }
    }

    private void addMember(HttpExchange exchange, ExpenseSplitter.ExpenseGroup group) throws IOException {
        String name = requiredText(readBody(exchange), "name", 80);
        synchronized (book.groups) {
            if (group.members.stream().anyMatch(m -> m.name().equalsIgnoreCase(name))) throw new BadRequest(409, "That member is already in this group.");
            ExpenseSplitter.Member member = new ExpenseSplitter.Member(UUID.randomUUID().toString(), name);
            group.members.add(member);
            try { book.persist(); }
            catch (IOException e) { group.members.remove(member); throw e; }
            json(exchange, 201, Map.of("member", Map.of("id", member.id(), "name", member.name())));
        }
    }

    private void addExpense(HttpExchange exchange, ExpenseSplitter.ExpenseGroup group) throws IOException {
        Map<String, Object> body = readBody(exchange);
        String description = requiredText(body, "description", 120);
        String payerId = requiredText(body, "payerId", 80);
        long total = cents(body.get("amount"));
        String mode = string(body.get("splitMode"));
        Map<String, Long> shares = new LinkedHashMap<>();
        synchronized (book.groups) {
            if (group.members.size() < 2) throw new BadRequest(400, "Add at least two members before recording an expense.");
            if (group.members.stream().noneMatch(m -> m.id().equals(payerId))) throw new BadRequest(400, "Select a valid payer.");
            if ("equal".equals(mode)) {
                splitEqually(group.members.stream().map(ExpenseSplitter.Member::id).toList(), total, shares);
            } else if ("selected".equals(mode)) {
                Object rawIds = body.get("memberIds");
                if (!(rawIds instanceof List<?> ids)) throw new BadRequest(400, "Choose who shares this expense.");
                List<String> selected = new ArrayList<>();
                for (Object id : ids) {
                    String value = string(id);
                    if (value == null || group.members.stream().noneMatch(m -> m.id().equals(value)) || selected.contains(value)) throw new BadRequest(400, "Choose valid members without duplicates.");
                    selected.add(value);
                }
                if (selected.isEmpty()) throw new BadRequest(400, "Choose at least one person in the split.");
                splitEqually(selected, total, shares);
            } else if ("exact".equals(mode)) {
                Object rawShares = body.get("shares");
                if (!(rawShares instanceof Map<?, ?> values)) throw new BadRequest(400, "Enter the exact share for each person.");
                for (var entry : values.entrySet()) {
                    String memberId = string(entry.getKey());
                    if (memberId == null || group.members.stream().noneMatch(m -> m.id().equals(memberId))) throw new BadRequest(400, "A share belongs to an unknown member.");
                    long share = centsAllowZero(entry.getValue());
                    if (share > 0) shares.put(memberId, share);
                }
                if (shares.isEmpty()) throw new BadRequest(400, "Enter at least one positive share.");
            } else throw new BadRequest(400, "Choose equal, selected, or exact split.");
            long sum = shares.values().stream().mapToLong(Long::longValue).sum();
            if (sum != total) throw new BadRequest(400, "Shares must add up to " + formatMoney(total) + ".");
            ExpenseSplitter.Expense expense = new ExpenseSplitter.Expense(description, payerId, total, shares, LocalDateTime.now().format(WHEN));
            group.expenses.add(expense);
            try { book.persist(); }
            catch (IOException e) { group.expenses.remove(expense); throw e; }
            json(exchange, 201, Map.of("expense", expenseJson(group, expense)));
        }
    }

    private void addPayment(HttpExchange exchange, ExpenseSplitter.ExpenseGroup group) throws IOException {
        Map<String, Object> body = readBody(exchange);
        String from = requiredText(body, "fromId", 80), to = requiredText(body, "toId", 80);
        long amount = cents(body.get("amount"));
        synchronized (book.groups) {
            if (from.equals(to)) throw new BadRequest(400, "A member cannot repay themselves.");
            if (group.members.stream().noneMatch(m -> m.id().equals(from)) || group.members.stream().noneMatch(m -> m.id().equals(to))) throw new BadRequest(400, "Choose two members in this group.");
            Map<String, Long> balances = book.balances(group);
            if (balances.getOrDefault(from, 0L) >= 0 || balances.getOrDefault(to, 0L) <= 0 || amount > -balances.getOrDefault(from, 0L) || amount > balances.getOrDefault(to, 0L)) {
                throw new BadRequest(400, "That repayment is larger than the amount currently owed between these balances.");
            }
            ExpenseSplitter.Payment payment = new ExpenseSplitter.Payment(from, to, amount, LocalDateTime.now().format(WHEN));
            group.payments.add(payment);
            try { book.persist(); }
            catch (IOException e) { group.payments.remove(payment); throw e; }
            json(exchange, 201, Map.of("payment", paymentJson(group, payment)));
        }
    }

    private Map<String, Object> state() {
        List<Map<String, Object>> groups = new ArrayList<>();
        for (ExpenseSplitter.ExpenseGroup group : book.groups) groups.add(groupJson(group));
        return Map.of("groups", groups);
    }

    private Map<String, Object> groupJson(ExpenseSplitter.ExpenseGroup group) {
        Map<String, Long> net = book.balances(group);
        Map<String, Long> paid = new LinkedHashMap<>(), owed = new LinkedHashMap<>();
        for (ExpenseSplitter.Member m : group.members) { paid.put(m.id(), 0L); owed.put(m.id(), 0L); }
        long total = 0;
        for (ExpenseSplitter.Expense e : group.expenses) {
            total += e.total(); paid.merge(e.paidBy(), e.total(), Long::sum);
            for (var share : e.shares().entrySet()) owed.merge(share.getKey(), share.getValue(), Long::sum);
        }
        List<Map<String, Object>> members = new ArrayList<>();
        for (ExpenseSplitter.Member m : group.members) members.add(Map.of("id", m.id(), "name", m.name(), "balanceCents", net.getOrDefault(m.id(), 0L), "paidCents", paid.getOrDefault(m.id(), 0L), "owedCents", owed.getOrDefault(m.id(), 0L)));
        List<Map<String, Object>> expenses = new ArrayList<>(); for (ExpenseSplitter.Expense e : group.expenses) expenses.add(expenseJson(group, e));
        List<Map<String, Object>> payments = new ArrayList<>(); for (ExpenseSplitter.Payment p : group.payments) payments.add(paymentJson(group, p));
        List<Map<String, Object>> suggestions = new ArrayList<>();
        for (ExpenseSplitter.Transfer t : book.settle(net)) suggestions.add(Map.of("fromId", t.from(), "fromName", book.memberName(group, t.from()), "toId", t.to(), "toName", book.memberName(group, t.to()), "amountCents", t.amount()));
        return Map.of("id", group.id, "name", group.name, "totalCents", total, "members", members, "expenses", expenses, "payments", payments, "suggestions", suggestions);
    }

    private Map<String, Object> expenseJson(ExpenseSplitter.ExpenseGroup group, ExpenseSplitter.Expense e) {
        Map<String, Long> shares = new LinkedHashMap<>(e.shares());
        return Map.of("description", e.description(), "payerId", e.paidBy(), "payerName", book.memberName(group, e.paidBy()), "totalCents", e.total(), "shares", shares, "when", e.when());
    }

    private Map<String, Object> paymentJson(ExpenseSplitter.ExpenseGroup group, ExpenseSplitter.Payment p) {
        return Map.of("fromId", p.from(), "fromName", book.memberName(group, p.from()), "toId", p.to(), "toName", book.memberName(group, p.to()), "amountCents", p.amount(), "when", p.when());
    }

    private void splitEqually(List<String> ids, long total, Map<String, Long> result) {
        if (ids.isEmpty()) throw new BadRequest(400, "Choose at least one person in the split.");
        long each = total / ids.size(), remainder = total % ids.size();
        for (int i = 0; i < ids.size(); i++) result.put(ids.get(i), each + (i < remainder ? 1 : 0));
    }

    private ExpenseSplitter.ExpenseGroup group(String id) {
        synchronized (book.groups) {
            return book.groups.stream().filter(g -> g.id.equals(id)).findFirst().orElseThrow(() -> new BadRequest(404, "Group not found."));
        }
    }

    private void serveAsset(HttpExchange exchange, String requestedPath) throws IOException {
        String relative = requestedPath.equals("/") ? "index.html" : requestedPath.substring(1);
        Path candidate = webRoot.resolve(relative).normalize();
        if (!candidate.startsWith(webRoot)) { send(exchange, 403, "text/plain; charset=utf-8", "Forbidden"); return; }
        if (!Files.isRegularFile(candidate)) { send(exchange, 404, "text/plain; charset=utf-8", "Not found"); return; }
        String type = switch (extension(candidate.getFileName().toString())) {
            case "html" -> "text/html; charset=utf-8"; case "css" -> "text/css; charset=utf-8";
            case "js" -> "text/javascript; charset=utf-8"; case "svg" -> "image/svg+xml";
            default -> "application/octet-stream";
        };
        byte[] bytes = Files.readAllBytes(candidate);
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.getResponseHeaders().set("Content-Security-Policy", "default-src 'self'; script-src 'self'; style-src 'self' https://fonts.googleapis.com; font-src 'self' https://fonts.gstatic.com; img-src 'self' data:; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'");
        exchange.getResponseHeaders().set("Cache-Control", "no-cache");
        exchange.sendResponseHeaders(200, bytes.length); exchange.getResponseBody().write(bytes);
    }

    private static String extension(String name) { int dot = name.lastIndexOf('.'); return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(); }
    private static String decode(String value) { return URLDecoder.decode(value, StandardCharsets.UTF_8); }

    private Map<String, Object> readBody(HttpExchange exchange) throws IOException {
        byte[] bytes = exchange.getRequestBody().readNBytes(MAX_BODY_BYTES + 1);
        if (bytes.length > MAX_BODY_BYTES) throw new BadRequest(413, "Request is too large.");
        Object value;
        try { value = new JsonParser(new String(bytes, StandardCharsets.UTF_8)).parse(); }
        catch (RuntimeException e) { throw new BadRequest(400, "Invalid JSON request."); }
        if (!(value instanceof Map<?, ?> map)) throw new BadRequest(400, "Expected a JSON object.");
        @SuppressWarnings("unchecked") Map<String, Object> result = (Map<String, Object>) map;
        return result;
    }

    private static String requiredText(Map<String, Object> body, String key, int maxLength) {
        String value = string(body.get(key));
        if (value == null || value.isBlank()) throw new BadRequest(400, "Enter a value for " + key + ".");
        value = value.trim();
        if (value.length() > maxLength) throw new BadRequest(400, "The " + key + " is too long.");
        return value;
    }

    private static String string(Object value) { return value instanceof String s ? s : null; }
    private static long cents(Object value) { return toCents(value, false); }
    private static long centsAllowZero(Object value) { return toCents(value, true); }
    private static long toCents(Object value, boolean zeroAllowed) {
        if (!(value instanceof String || value instanceof BigDecimal || value instanceof Number)) throw new BadRequest(400, "Enter a valid amount.");
        try {
            BigDecimal amount = new BigDecimal(value.toString()).setScale(2, RoundingMode.UNNECESSARY);
            long cents = amount.movePointRight(2).longValueExact();
            if (cents < 0 || (!zeroAllowed && cents == 0)) throw new ArithmeticException();
            return cents;
        } catch (ArithmeticException | NumberFormatException e) { throw new BadRequest(400, zeroAllowed ? "Enter zero or a positive amount with at most two decimal places." : "Enter a positive amount with at most two decimal places."); }
    }

    private static String formatMoney(long cents) { return String.format(java.util.Locale.ROOT, "%.2f", cents / 100.0); }

    private static void json(HttpExchange exchange, int status, Object body) throws IOException {
        send(exchange, status, "application/json; charset=utf-8", JsonWriter.stringify(body));
    }

    private static void send(HttpExchange exchange, int status, String type, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.getResponseHeaders().set("Content-Security-Policy", "default-src 'self'; script-src 'self'; style-src 'self' https://fonts.googleapis.com; font-src 'self' https://fonts.gstatic.com; img-src 'self' data:; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'");
        exchange.sendResponseHeaders(status, bytes.length); exchange.getResponseBody().write(bytes);
    }

    private static String safeMessage(Exception e) { return e.getMessage() == null ? "Invalid request." : e.getMessage(); }

    private static final class BadRequest extends RuntimeException {
        final int status;
        BadRequest(int status, String message) { super(message); this.status = status; }
    }

    /** Small JSON parser/writer so the project stays dependency-free. */
    private static final class JsonParser {
        private final String text; private int cursor;
        JsonParser(String text) { this.text = text; }
        Object parse() { Object value = value(); whitespace(); if (cursor != text.length()) throw new IllegalArgumentException(); return value; }
        private Object value() {
            whitespace(); if (cursor >= text.length()) throw new IllegalArgumentException();
            return switch (text.charAt(cursor)) {
                case '{' -> object(); case '[' -> array(); case '"' -> stringValue();
                case 't' -> literal("true", Boolean.TRUE); case 'f' -> literal("false", Boolean.FALSE); case 'n' -> literal("null", null);
                default -> number();
            };
        }
        private Map<String, Object> object() {
            cursor++; whitespace(); Map<String, Object> result = new LinkedHashMap<>();
            if (take('}')) return result;
            do { whitespace(); if (cursor >= text.length() || text.charAt(cursor) != '"') throw new IllegalArgumentException(); String key = stringValue(); whitespace(); expect(':'); result.put(key, value()); whitespace(); if (take('}')) return result; expect(','); } while (true);
        }
        private List<Object> array() {
            cursor++; whitespace(); List<Object> result = new ArrayList<>();
            if (take(']')) return result;
            do { result.add(value()); whitespace(); if (take(']')) return result; expect(','); } while (true);
        }
        private String stringValue() {
            expect('"'); StringBuilder out = new StringBuilder();
            while (cursor < text.length()) {
                char c = text.charAt(cursor++);
                if (c == '"') return out.toString();
                if (c == '\\') {
                    if (cursor >= text.length()) throw new IllegalArgumentException();
                    char esc = text.charAt(cursor++);
                    switch (esc) {
                        case '"', '\\', '/' -> out.append(esc); case 'b' -> out.append('\b'); case 'f' -> out.append('\f');
                        case 'n' -> out.append('\n'); case 'r' -> out.append('\r'); case 't' -> out.append('\t');
                        case 'u' -> { if (cursor + 4 > text.length()) throw new IllegalArgumentException(); out.append((char) Integer.parseInt(text.substring(cursor, cursor + 4), 16)); cursor += 4; }
                        default -> throw new IllegalArgumentException();
                    }
                } else { if (c < 0x20) throw new IllegalArgumentException(); out.append(c); }
            }
            throw new IllegalArgumentException();
        }
        private Object number() {
            int start = cursor;
            if (take('-')) { }
            while (cursor < text.length() && Character.isDigit(text.charAt(cursor))) cursor++;
            if (take('.')) while (cursor < text.length() && Character.isDigit(text.charAt(cursor))) cursor++;
            if (cursor < text.length() && (text.charAt(cursor) == 'e' || text.charAt(cursor) == 'E')) { cursor++; if (cursor < text.length() && (text.charAt(cursor) == '+' || text.charAt(cursor) == '-')) cursor++; while (cursor < text.length() && Character.isDigit(text.charAt(cursor))) cursor++; }
            if (start == cursor) throw new IllegalArgumentException();
            return new BigDecimal(text.substring(start, cursor));
        }
        private Object literal(String word, Object value) { if (!text.startsWith(word, cursor)) throw new IllegalArgumentException(); cursor += word.length(); return value; }
        private void whitespace() { while (cursor < text.length() && Character.isWhitespace(text.charAt(cursor))) cursor++; }
        private boolean take(char c) { if (cursor < text.length() && text.charAt(cursor) == c) { cursor++; return true; } return false; }
        private void expect(char c) { if (!take(c)) throw new IllegalArgumentException(); }
    }

    private static final class JsonWriter {
        static String stringify(Object value) { StringBuilder out = new StringBuilder(); append(out, value); return out.toString(); }
        private static void append(StringBuilder out, Object value) {
            if (value == null) out.append("null");
            else if (value instanceof String s) quote(out, s);
            else if (value instanceof Number || value instanceof Boolean) out.append(value);
            else if (value instanceof Map<?, ?> map) {
                out.append('{'); boolean first = true;
                for (var entry : map.entrySet()) { if (!first) out.append(','); first = false; quote(out, String.valueOf(entry.getKey())); out.append(':'); append(out, entry.getValue()); }
                out.append('}');
            } else if (value instanceof Iterable<?> items) {
                out.append('['); boolean first = true; for (Object item : items) { if (!first) out.append(','); first = false; append(out, item); } out.append(']');
            } else quote(out, String.valueOf(value));
        }
        private static void quote(StringBuilder out, String text) {
            out.append('"');
            for (int i = 0; i < text.length(); i++) { char c = text.charAt(i); switch (c) {
                case '"' -> out.append("\\\""); case '\\' -> out.append("\\\\"); case '\b' -> out.append("\\b"); case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n"); case '\r' -> out.append("\\r"); case '\t' -> out.append("\\t");
                default -> { if (c < 0x20) out.append(String.format("\\u%04x", (int)c)); else out.append(c); }
            } }
            out.append('"');
        }
    }
}
