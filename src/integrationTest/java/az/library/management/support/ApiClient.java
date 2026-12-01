package az.library.management.support;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Real HTTP against a running application (random port): real Tomcat threads, so every request gets its own pooled
 * connection and its own transaction. HTTP/1.1, UTF-8 bodies. Thread-safe.
 */
public final class ApiClient {

    public static final ObjectMapper JSON = JsonMapper.builder().build();

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(90);

    private final String baseUrl;
    private final String bearerToken;

    /** A client that calls as the librarian. */
    public ApiClient(int port) {
        this("http://localhost:" + port, TestTokens.librarian());
    }

    private ApiClient(String baseUrl, String bearerToken) {
        this.baseUrl = baseUrl;
        this.bearerToken = bearerToken;
    }

    /** The same server with another token; null sends no Authorization header. */
    public ApiClient withToken(String token) {
        return new ApiClient(baseUrl, token);
    }

    public ApiClient asMember(long memberId) {
        return withToken(TestTokens.member(memberId));
    }

    public ApiClient anonymous() {
        return withToken(null);
    }

    public String baseUrl() {
        return baseUrl;
    }

    // ------------------------------------------------------------------------------------------ domain shortcuts

    public Response createBook(String title, int totalCopies, long authorId) {
        return post("/api/books", json("title", title, "authorIds", List.of(authorId), "totalCopies", totalCopies));
    }

    public Response createAuthor(String fullName) {
        return post("/api/authors", json("fullName", fullName));
    }

    public Response getAuthor(long id) {
        return get("/api/authors/" + id);
    }

    public Response renameAuthor(long id, String fullName) {
        return put("/api/authors/" + id, json("fullName", fullName));
    }

    public Response deleteAuthor(long id) {
        return delete("/api/authors/" + id, null);
    }

    public Response createMember(String fullName, String email) {
        return post("/api/members", json("fullName", fullName, "email", email));
    }

    public Response borrow(long bookId, long memberId) {
        return post("/api/loans", json("bookId", bookId, "memberId", memberId));
    }

    public Response returnLoan(long loanId) {
        return send(request("/api/loans/" + loanId + "/return", null).POST(HttpRequest.BodyPublishers.noBody()));
    }

    public Response getBook(long id) {
        return get("/api/books/" + id);
    }

    public Response getLoan(long id) {
        return get("/api/loans/" + id);
    }

    public Response getMember(long id) {
        return get("/api/members/" + id);
    }

    // ------------------------------------------------------------------------------------------ administration

    /** PUT /books/{id}; a null {@code isbn} is omitted from the body (which removes the ISBN). */
    public Response updateBook(long id, String title, List<Long> authorIds, String isbn) {
        String body = isbn == null ? json("title", title, "authorIds", authorIds)
                : json("title", title, "authorIds", authorIds, "isbn", isbn);
        return put("/api/books/" + id, body);
    }

    public Response archiveBook(long id) {
        return postNoBody("/api/books/" + id + "/archive");
    }

    public Response reactivateBook(long id) {
        return postNoBody("/api/books/" + id + "/reactivate");
    }

    public Response deleteBook(long id) {
        return delete("/api/books/" + id, null);
    }

    /** POST /books/{id}/stock-adjustments; {@code type} is ADD or WITHDRAW. */
    public Response adjustStock(long bookId, String type, int copies, String reason) {
        return post("/api/books/" + bookId + "/stock-adjustments",
                json("type", type, "copies", copies, "reason", reason));
    }

    public Response stockAdjustments(long bookId) {
        return get("/api/books/" + bookId + "/stock-adjustments");
    }

    public Response updateMember(long id, String fullName, String email) {
        return put("/api/members/" + id, json("fullName", fullName, "email", email));
    }

    public Response deactivateMember(long id) {
        return postNoBody("/api/members/" + id + "/deactivate");
    }

    public Response reactivateMember(long id) {
        return postNoBody("/api/members/" + id + "/reactivate");
    }

    public Response deleteMember(long id) {
        return delete("/api/members/" + id, null);
    }

    // ------------------------------------------------------------------------------------------ raw HTTP

    public Response get(String path) {
        return get(path, null);
    }

    public Response get(String path, String acceptLanguage) {
        return send(request(path, acceptLanguage).GET());
    }

    public Response post(String path, String body) {
        return post(path, body, null);
    }

    public Response post(String path, String body, String acceptLanguage) {
        return send(request(path, acceptLanguage)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)));
    }

    public Response postNoBody(String path) {
        return send(request(path, null).POST(HttpRequest.BodyPublishers.noBody()));
    }

    public Response put(String path, String body) {
        return put(path, body, null);
    }

    public Response put(String path, String body, String acceptLanguage) {
        return send(request(path, acceptLanguage)
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)));
    }

    public Response patch(String path, String body) {
        return send(request(path, null)
                .header("Content-Type", "application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)));
    }

    public Response delete(String path, String acceptLanguage) {
        return send(request(path, acceptLanguage).DELETE());
    }

    public Response send(HttpRequest.Builder builder) {
        HttpRequest request = builder.build();
        try {
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new Response(request.method() + " " + request.uri().getPath(), response);
        } catch (IOException e) {
            throw new UncheckedIOException(request.method() + " " + request.uri() + " failed", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted during " + request.uri(), e);
        }
    }

    public HttpRequest.Builder request(String path, String acceptLanguage) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(REQUEST_TIMEOUT);
        if (bearerToken != null) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        if (acceptLanguage != null) {
            builder.header("Accept-Language", acceptLanguage);
        }
        return builder;
    }

    /** Builds a JSON object from alternating name/value pairs (values: String, Number, Boolean, List, null). */
    public static String json(Object... namesAndValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            map.put((String) namesAndValues[i], namesAndValues[i + 1]);
        }
        return JSON.writeValueAsString(map);
    }

    /** An HTTP response with its body parsed as JSON when possible. */
    public static final class Response {

        private final String call;
        private final HttpResponse<String> raw;
        private final JsonNode json;

        Response(String call, HttpResponse<String> raw) {
            this.call = call;
            this.raw = raw;
            JsonNode parsed = null;
            String body = raw.body();
            if (body != null && !body.isBlank()) {
                try {
                    parsed = JSON.readTree(body);
                } catch (RuntimeException notJson) {
                    parsed = null;
                }
            }
            this.json = parsed;
        }

        public int status() {
            return raw.statusCode();
        }

        public String body() {
            return raw.body();
        }

        public JsonNode json() {
            if (json == null) {
                throw new AssertionError(this + " has no JSON body");
            }
            return json;
        }

        public String header(String name) {
            return raw.headers().firstValue(name).orElse(null);
        }

        public String contentType() {
            return header("Content-Type");
        }

        public String code() {
            return text("code");
        }

        public String message() {
            return text("message");
        }

        public long id() {
            return json().path("id").asLong();
        }

        /** Text of a top-level field, or null when absent / JSON null / no JSON body. */
        public String text(String field) {
            if (json == null) {
                return null;
            }
            JsonNode node = json.get(field);
            return node == null || node.isNull() ? null : node.asString();
        }

        /** Message of the first {@code errors[]} entry for {@code field}, or null. */
        public String fieldError(String field) {
            if (json == null || !json.has("errors")) {
                return null;
            }
            for (JsonNode error : json.get("errors")) {
                if (field.equals(error.path("field").asString(null))) {
                    return error.path("message").asString(null);
                }
            }
            return null;
        }

        public boolean is5xx() {
            return status() >= 500;
        }

        @Override
        public String toString() {
            return call + " -> " + status() + " " + raw.body();
        }
    }
}
