package app.replydraft.ime;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import javax.net.ssl.SSLException;

final class OpenAiTutor {
    static final String OFFICIAL_BASE = "https://api.openai.com/v1";
    private static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;
    private static final String INSTRUCTIONS =
        "Write an editable plain-text reply to the latest message using the context in the order provided. "
        + "Match the language and tone of the latest message. When explaining a problem, show the essential "
        + "steps and check the result. If important information is missing, ask one specific question. "
        + "Use Unicode for simple equations. Output only the reply.";

    private OpenAiTutor() {}

    static final class Failure extends IOException {
        final int message;

        Failure(int message) {
            this.message = message;
        }
    }

    static String answer(LocalSettings.Configuration config, List<QuestionDraft.Item> context, Locale fallback)
            throws IOException, JSONException, java.security.GeneralSecurityException {
        JSONArray content = new JSONArray();
        for (QuestionDraft.Item item : context) {
            if (item.image != null) {
                content.put(new JSONObject().put("type", "input_image").put("image_url", item.imageUrl()));
            }
            if (!item.text.isEmpty()) {
                content.put(new JSONObject().put("type", "input_text").put("text", item.text));
            }
        }
        return send(config, request(config.model, INSTRUCTIONS
            + " When no language is apparent, use " + fallback.toLanguageTag() + ".")
            .put("input", new JSONArray().put(new JSONObject().put("role", "user").put("content", content))),
            90000);
    }

    static void testConnection(LocalSettings.Configuration config)
            throws IOException, JSONException, java.security.GeneralSecurityException {
        send(config, request(config.model, "Reply with OK.").put("input", "Connection test"), 45000);
    }

    static String normalizeBase(String value) throws URISyntaxException {
        URI base = new URI(value.trim()).parseServerAuthority();
        if (!"https".equalsIgnoreCase(base.getScheme()) || base.getHost() == null
                || base.getRawUserInfo() != null || base.getRawQuery() != null || base.getRawFragment() != null) {
            throw new URISyntaxException("", "Expected an HTTPS API base address");
        }
        String path = base.getRawPath().replaceFirst("/+$", "");
        if (path.endsWith("/responses")) {
            path = path.substring(0, path.length() - "/responses".length()).replaceFirst("/+$", "");
        }
        return "https://" + base.getHost().toLowerCase(Locale.ROOT)
            + (base.getPort() == -1 || base.getPort() == 443 ? "" : ":" + base.getPort()) + path;
    }

    static String destination(String apiBase) {
        return URI.create(apiBase).getRawAuthority();
    }

    static boolean plausibleKey(String key) {
        return key.matches("[A-Za-z0-9._~+/-]+=*");
    }

    private static JSONObject request(String model, String instructions) throws JSONException {
        return new JSONObject().put("model", model).put("instructions", instructions).put("store", false);
    }

    private static String send(LocalSettings.Configuration config, JSONObject request, int readTimeout)
            throws IOException, JSONException, java.security.GeneralSecurityException {
        String apiKey = config.apiKey();
        if (!plausibleKey(apiKey)) {
            throw new Failure(R.string.need_configuration);
        }
        byte[] body = request.toString().getBytes(StandardCharsets.UTF_8);
        HttpURLConnection connection = (HttpURLConnection) new URL(config.apiBase + "/responses").openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(readTimeout);
            connection.setRequestProperty("Authorization", "Bearer " + apiKey);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setRequestProperty("Accept", "application/json, text/event-stream");
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(body.length);
            try (OutputStream stream = connection.getOutputStream()) {
                stream.write(body);
            }
            int status = connection.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                throw new Failure(errorMessage(status, errorCode(connection)));
            }
            try (InputStream stream = connection.getInputStream()) {
                String contentType = connection.getContentType();
                if (contentType != null && contentType.startsWith("text/event-stream")) {
                    return streamedOutput(stream);
                }
                return outputText(new JSONObject(new String(readBytes(stream, MAX_RESPONSE_BYTES,
                    R.string.response_too_large), StandardCharsets.UTF_8)));
            }
        } finally {
            connection.disconnect();
        }
    }

    private static String streamedOutput(InputStream stream) throws IOException, JSONException {
        byte[] bytes = readBytes(stream, MAX_RESPONSE_BYTES, R.string.response_too_large);
        BufferedReader reader = new BufferedReader(new InputStreamReader(
            new java.io.ByteArrayInputStream(bytes), StandardCharsets.UTF_8));
        StringBuilder data = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.startsWith("data:")) {
                if (data.length() > 0) {
                    data.append('\n');
                }
                data.append(line.substring(5).trim());
            } else if (line.isEmpty() && data.length() > 0) {
                String event = data.toString();
                data.setLength(0);
                if ("[DONE]".equals(event)) {
                    break;
                }
                String output = eventOutput(new JSONObject(event));
                if (output != null) {
                    return output;
                }
            }
        }
        if (data.length() > 0 && !"[DONE]".contentEquals(data)) {
            String output = eventOutput(new JSONObject(data.toString()));
            if (output != null) {
                return output;
            }
        }
        throw new Failure(R.string.incomplete_response);
    }

    private static String eventOutput(JSONObject event) throws IOException, JSONException {
        switch (event.optString("type")) {
            case "response.completed": return outputText(event.getJSONObject("response"));
            case "error": throw new Failure(errorMessage(0, event.optString("code")));
            case "response.failed":
                JSONObject response = event.optJSONObject("response");
                JSONObject error = response == null ? null : response.optJSONObject("error");
                throw new Failure(errorMessage(0, error == null ? "" : error.optString("code")));
            case "response.incomplete": throw new Failure(R.string.incomplete_response);
            default: return null;
        }
    }

    private static String outputText(JSONObject response) throws IOException, JSONException {
        if (!"completed".equals(response.optString("status"))) {
            throw new Failure(R.string.incomplete_response);
        }
        StringBuilder answer = new StringBuilder();
        JSONArray output = response.getJSONArray("output");
        for (int i = 0; i < output.length(); i++) {
            JSONObject item = output.getJSONObject(i);
            if (!"message".equals(item.optString("type")) || !"assistant".equals(item.optString("role"))) {
                continue;
            }
            JSONArray content = item.getJSONArray("content");
            for (int j = 0; j < content.length(); j++) {
                JSONObject part = content.getJSONObject(j);
                if ("refusal".equals(part.optString("type"))) {
                    throw new Failure(R.string.model_refusal);
                }
                if ("output_text".equals(part.optString("type"))) {
                    if (answer.length() > 0) {
                        answer.append('\n');
                    }
                    answer.append(part.getString("text"));
                }
            }
        }
        String text = answer.toString().trim();
        if (text.isEmpty()) {
            throw new Failure(R.string.empty_response);
        }
        return text;
    }

    static byte[] readBytes(InputStream stream, int limit, int limitMessage) throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int length;
        while ((length = stream.read(buffer)) != -1) {
            if (result.size() + length > limit) {
                throw new Failure(limitMessage);
            }
            result.write(buffer, 0, length);
        }
        return result.toByteArray();
    }

    private static String errorCode(HttpURLConnection connection) {
        try (InputStream stream = connection.getErrorStream()) {
            if (stream == null) {
                return "";
            }
            JSONObject payload = new JSONObject(new String(readBytes(stream, 16384,
                R.string.response_too_large), StandardCharsets.UTF_8));
            JSONObject error = payload.optJSONObject("error");
            return error == null ? payload.optString("code") : error.optString("code");
        } catch (IOException | JSONException ignored) {
            return "";
        }
    }

    static int connectionError(IOException error) {
        if (error instanceof UnknownHostException) {
            return R.string.error_dns;
        }
        if (error instanceof SSLException) {
            return R.string.error_tls;
        }
        if (error instanceof ConnectException || error instanceof NoRouteToHostException) {
            return R.string.error_connect;
        }
        if (error instanceof SocketTimeoutException) {
            return R.string.error_timeout;
        }
        return R.string.error_network;
    }

    private static int errorMessage(int status, String code) {
        switch (code) {
            case "insufficient_quota": return R.string.error_quota;
            case "rate_limit_exceeded": return R.string.error_rate;
            case "model_not_found": return R.string.error_model_access;
            case "invalid_api_key": return R.string.error_key;
            case "missing_scope":
            case "insufficient_permissions": return R.string.error_permission;
            case "unsupported_country_region_territory": return R.string.error_region;
            default: break;
        }
        switch (status) {
            case 400: return R.string.error_parameters;
            case 401: return R.string.error_key;
            case 403:
            case 404: return R.string.error_model_access;
            case 429: return R.string.error_rate;
            default: return R.string.error_api;
        }
    }
}
