import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.*;

/**
 * NewsBot: polls news feeds for one hour and posts new headlines to Discord.
 *
 * Setup:
 *   1. In Discord: Channel Settings > Integrations > Webhooks > New Webhook > Copy URL
 *   2. export DISCORD_WEBHOOK_URL="https://discord.com/api/webhooks/..."
 *   3. javac NewsBot.java && java NewsBot
 */
public class NewsBot {

    static final String WEBHOOK = System.getenv("DISCORD_WEBHOOK_URL");

    // Add or remove feeds here
    static final List<String> FEEDS = List.of(
        "https://feeds.bbci.co.uk/news/world/rss.xml",
        "https://feeds.npr.org/1001/rss.xml",
        "https://hnrss.org/frontpage",
        "https://www.reddit.com/r/worldnews/top/.rss?t=day",
        "https://www.reddit.com/r/technology/top/.rss?t=day"
    );

    static final Duration RUN_FOR = Duration.ofHours(1);
    static final Duration INTERVAL = Duration.ofMinutes(10);
    static final int MAX_PER_FEED = 5;   // newest items taken per feed each round

    static final HttpClient HTTP = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(15))
        .build();

    public static void main(String[] args) throws Exception {
        if (WEBHOOK == null || WEBHOOK.isBlank()) {
            System.err.println("Set the DISCORD_WEBHOOK_URL environment variable first.");
            return;
        }

        Set<String> seen = new HashSet<>();
        Instant end = Instant.now().plus(RUN_FOR);
        postToDiscord("🤖 NewsBot started. Watching feeds for " + RUN_FOR.toMinutes() + " minutes.");

        int round = 1;
        while (Instant.now().isBefore(end)) {
            System.out.println("Round " + round++ + "...");
            List<String> fresh = new ArrayList<>();

            for (String feed : FEEDS) {
                try {
                    for (String line : fetchHeadlines(feed, seen)) fresh.add(line);
                } catch (Exception e) {
                    System.err.println("Failed " + feed + ": " + e.getMessage());
                }
            }

            if (!fresh.isEmpty()) sendInChunks(fresh);

            if (Instant.now().plus(INTERVAL).isAfter(end)) break;
            Thread.sleep(INTERVAL.toMillis());
        }

        postToDiscord("✅ NewsBot finished its run.");
    }

    /** Downloads one feed and returns formatted lines for items not seen before. */
    static List<String> fetchHeadlines(String url, Set<String> seen) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
            .header("User-Agent", "NewsBot/1.0 (personal project)")
            .timeout(Duration.ofSeconds(20))
            .GET().build();
        HttpResponse<byte[]> res = HTTP.send(req, HttpResponse.BodyHandlers.ofByteArray());
        if (res.statusCode() != 200) throw new RuntimeException("HTTP " + res.statusCode());

        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true); // safety
        Document doc = f.newDocumentBuilder().parse(new ByteArrayInputStream(res.body()));

        // RSS uses <item>, Atom (Reddit) uses <entry>
        NodeList nodes = doc.getElementsByTagName("item");
        boolean atom = false;
        if (nodes.getLength() == 0) {
            nodes = doc.getElementsByTagName("entry");
            atom = true;
        }

        List<String> out = new ArrayList<>();
        for (int i = 0; i < nodes.getLength() && out.size() < MAX_PER_FEED; i++) {
            Element el = (Element) nodes.item(i);
            String title = text(el, "title");
            String link = atom ? atomLink(el) : text(el, "link");
            if (title.isEmpty() || link.isEmpty()) continue;
            if (seen.add(link)) {
                out.add("• **" + title.replace("*", "") + "**\n" + link);
            }
        }
        return out;
    }

    static String text(Element parent, String tag) {
        NodeList l = parent.getElementsByTagName(tag);
        return l.getLength() == 0 ? "" : l.item(0).getTextContent().trim();
    }

    static String atomLink(Element entry) {
        NodeList l = entry.getElementsByTagName("link");
        return l.getLength() == 0 ? "" : ((Element) l.item(0)).getAttribute("href");
    }

    /** Discord messages max out at 2000 chars, so batch lines under that. */
    static void sendInChunks(List<String> lines) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            if (sb.length() + line.length() + 2 > 1800) {
                postToDiscord(sb.toString());
                sb.setLength(0);
            }
            sb.append(line).append("\n\n");
        }
        if (sb.length() > 0) postToDiscord(sb.toString());
    }

    static void postToDiscord(String message) throws Exception {
        String json = "{\"content\":\"" + escape(message) + "\"}";
        HttpRequest req = HttpRequest.newBuilder(URI.create(WEBHOOK))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json))
            .build();
        HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() >= 300) {
            System.err.println("Discord error " + res.statusCode() + ": " + res.body());
        }
        Thread.sleep(1200); // stay under Discord's rate limit
    }

    static String escape(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"'  -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default   -> { if (c < 0x20) b.append(String.format("\\u%04x", (int) c)); else b.append(c); }
            }
        }
        return b.toString();
    }
}
