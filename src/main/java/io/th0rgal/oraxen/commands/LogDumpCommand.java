package io.th0rgal.oraxen.commands;

import com.google.common.net.InetAddresses;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.th0rgal.oraxen.OraxenPlugin;
import io.th0rgal.oraxen.configs.Settings;
import io.th0rgal.oraxen.utils.LU;
import io.th0rgal.oraxen.utils.SchedulerUtil;
import io.th0rgal.oraxen.utils.logs.Logs;
import io.th0rgal.oraxen.configs.Message;
import io.th0rgal.oraxen.utils.AdventureUtils;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.regex.Pattern;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public class LogDumpCommand {
    private static final int MAX_LOG_LENGTH = 10 * 1024 * 1024;
    private static final Pattern IPV4 = Pattern.compile("(?<![\\w-])(?:[0-9]{1,3}\\.){3}[0-9]{1,3}(?![\\w-])");
    private static final Pattern IPV6 = Pattern.compile("(?i)(?<![a-f0-9:])(?:[a-f0-9]{0,4}:){2,7}[a-f0-9]{0,4}(?![a-f0-9:])");


    OraxenCommand getLogDumpCommand() {
        return new OraxenCommand("dump-log")
                .withPermission("oraxen.command.dumplog")
                .executes((sender, args) -> {
                    SchedulerUtil.runTaskAsync(() -> {
                        String logfile;

                        try {
                            Path path = OraxenPlugin.get().getDataFolder().getAbsoluteFile().getParentFile().getParentFile()
                                    .toPath().resolve("logs/latest.log");
                            Object secretVal = Settings.STUDIO_SECRET.getValue();
                            String configuredSecret = secretVal == null ? "" : secretVal.toString().trim();
                            logfile = redactSensitiveLogContent(Files.readString(path) + "\n\n" + new LU().hr(), configuredSecret);
                        } catch (Exception e) {
                            report(sender, Message.MISSING_LOGS);
                            if (Settings.DEBUG.toBool())
                                Logs.debug(e);
                            return;
                        }

                        try {
                            String url = upload(logfile, true);
                            report(sender, Message.LOGFILE_DUMPED, AdventureUtils.tagResolver("uri", url));
                        } catch (IOException e) {
                            report(sender, Message.LOGFILE_MCLOG_ERROR);
                            if (Settings.DEBUG.toBool())
                                Logs.debug(e);
                            try {
                                report(sender, Message.LOGFILE_DUMPED,
                                        AdventureUtils.tagResolver("uri", upload(logfile, false)));
                            } catch (IOException ex) {
                                report(sender, Message.LOGFILE_PASTEBIN_ERROR);
                                if (Settings.DEBUG.toBool())
                                    Logs.debug(ex);
                            }
                        }
                    });
                });

    }

    static String redactSensitiveLogContent(String logContent, String studioSecret) {
        if (logContent == null) return "";
        String redacted = logContent
                .replaceAll("https?://atlas\\.oraxen\\.com(?::8080)?/.*", "*redacted pack url*")
                .replaceAll("oxn_studio_[A-Za-z0-9._-]+", "*redacted studio secret*");
        if (studioSecret != null && !studioSecret.isBlank()) {
            redacted = redacted.replace(studioSecret, "*redacted studio secret*");
        }
        redacted = IPV4.matcher(redacted).replaceAll("[IP]");
        redacted = IPV6.matcher(redacted).replaceAll(match ->
                InetAddresses.isInetAddress(match.group()) ? "[IP]" : match.group());
        redacted = redacted.trim();
        return redacted.substring(0, Math.min(redacted.length(), MAX_LOG_LENGTH));
    }

    /**
     * Reports the outcome to the console and, when the command was not run from the console,
     * to the sender as well so a player does not get a silent no-op.
     */
    private void report(CommandSender sender, Message message, TagResolver... placeholders) {
        message.log(placeholders);
        if (sender != null && !(sender instanceof ConsoleCommandSender))
            message.send(sender, placeholders);
    }

    private static String upload(String log, boolean mcLogs) throws IOException {
        String endpoint = mcLogs ? "https://api.mclo.gs/1/log" : "https://hastebin.com/documents";
        String body = mcLogs ? "content=" + URLEncoder.encode(log, StandardCharsets.UTF_8) : log;
        HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(Duration.ofSeconds(30))
                .header("User-Agent", "Oraxen")
                .header("Content-Type", mcLogs ? "application/x-www-form-urlencoded" : "text/plain; charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        try (HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2)
                throw new IOException("Log upload returned HTTP " + response.statusCode());
            JsonObject result = JsonParser.parseString(response.body()).getAsJsonObject();
            if (mcLogs && result.has("success") && result.get("success").getAsBoolean() && result.has("url")) {
                String url = result.get("url").getAsString();
                if (url.startsWith("https://mclo.gs/")) return url;
            }
            if (!mcLogs && result.has("key")) {
                String key = result.get("key").getAsString();
                if (key.matches("[a-zA-Z0-9_-]+")) return "https://hastebin.com/raw/" + key;
            }
            throw new IOException("Log upload failed");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Log upload interrupted", e);
        } catch (RuntimeException e) {
            throw new IOException("Invalid log upload response", e);
        }
    }
}
