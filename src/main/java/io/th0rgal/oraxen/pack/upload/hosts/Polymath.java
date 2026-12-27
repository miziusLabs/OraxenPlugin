package io.th0rgal.oraxen.pack.upload.hosts;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import io.th0rgal.oraxen.configs.Settings;
import io.th0rgal.oraxen.utils.MultipartBody;
import io.th0rgal.oraxen.utils.logs.Logs;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;

public class Polymath implements HostingProvider {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration UPLOAD_TIMEOUT = Duration.ofMinutes(5);

    private final String serverAddress;
    private volatile UploadedPack pack;

    public Polymath(String serverAddress) {
        this.serverAddress = (serverAddress.startsWith("http://") || serverAddress.startsWith("https://") ? "" : "https://") + serverAddress + (serverAddress.endsWith("/") ? "" : "/");
    }

    @Override
    public boolean uploadPack(File resourcePack) {
        try (HttpClient httpClient = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build()) {
            try (MultipartBody body = MultipartBody.create()
                    .addPart("id", Settings.POLYMATH_SECRET.toString())
                    .addPart("pack", resourcePack)) {
            HttpRequest request = HttpRequest.newBuilder(URI.create(serverAddress + "upload"))
                    .timeout(UPLOAD_TIMEOUT)
                    .header("Content-Type", body.contentType())
                    .POST(body.bodyPublisher())
                    .build();

            var response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) return false;
            String responseString = response.body();
            JsonObject jsonOutput;
            try {
                jsonOutput = JsonParser.parseString(responseString).getAsJsonObject();
            } catch (JsonSyntaxException e) {
                Logs.logError("The resource pack could not be uploaded due to a malformed response.");
                Logs.logWarning("This is usually due to the resourcepack server being down.");
                return false;
            }
            if (jsonOutput.has("url") && jsonOutput.has("sha1")) {
                pack = UploadedPack.of(normalizePackUrl(jsonOutput.get("url").getAsString()), jsonOutput.get("sha1").getAsString());
                return true;
            }

            if (jsonOutput.has("error"))
                Logs.logError("The upload failed because <blue>" + jsonOutput.get("error").getAsString() + "</blue>.");
            Logs.logError("The server response was <blue>" + jsonOutput + "</blue>.");
            Logs.logError("The resource pack has not been uploaded to the server. Usually this is due to an excessive size.");
            return false;
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            Logs.logError("The resource pack has not been uploaded to the server. Usually this is due to an excessive size.");
            if (ex.getMessage() != null) Logs.logWarning(ex.getMessage());
            Logs.debug(ex);
            return false;
        } catch (IllegalArgumentException | IllegalStateException | UncheckedIOException | IOException ex) {
            Logs.logError("The resource pack has not been uploaded to the server. Usually this is due to an excessive size.");
            if (ex.getMessage() != null) Logs.logWarning(ex.getMessage());
            Logs.debug(ex);
            return false;
        }
    }

    static String normalizePackUrl(String rawUrl) {
        if (rawUrl == null) return null;
        if (rawUrl.startsWith("http://atlas.oraxen.com:8080/")) {
            return "https://atlas.oraxen.com/" + rawUrl.substring("http://atlas.oraxen.com:8080/".length());
        }
        if (rawUrl.startsWith("http://atlas.oraxen.com/")) {
            return "https://atlas.oraxen.com/" + rawUrl.substring("http://atlas.oraxen.com/".length());
        }
        return rawUrl;
    }

    @Override
    public String getPackURL() {
        UploadedPack current = pack;
        return current == null ? null : current.getPackURL();
    }

    @Override
    public byte[] getSHA1() {
        UploadedPack current = pack;
        return current == null ? null : current.getSHA1();
    }

    @Override
    public String getOriginalSHA1() {
        UploadedPack current = pack;
        return current == null ? null : current.getOriginalSHA1();
    }

    @Override
    public UUID getPackUUID() {
        UploadedPack current = pack;
        return current == null ? null : current.getPackUUID();
    }

}
