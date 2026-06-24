package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;
import org.jsoup.select.NodeTraversor;
import org.jsoup.select.NodeVisitor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * EPUB extractor.
 *
 * <p>An EPUB is a ZIP of XHTML documents plus an OPF package file that declares
 * the <b>spine</b> (the reading order). Text is emitted in spine order — parsing
 * {@code META-INF/container.xml} to locate the OPF, then walking the OPF
 * {@code <manifest>}/{@code <spine>}. If no OPF/spine is present we fall back to
 * concatenating the content documents in (stable) entry-name order.</p>
 *
 * <p>DRM-protected EPUBs (those carrying {@code META-INF/encryption.xml}) are
 * refused with a {@link DrmProtectedException}. XHTML is stripped to text while
 * preserving paragraph breaks so the downstream segmentation (which can split on
 * newlines) still works.</p>
 */
public class EpubFileRepository extends BaseDocumentRepository
{
    private static final String CONTAINER_ENTRY = "meta-inf/container.xml";
    private static final String ENCRYPTION_ENTRY = "meta-inf/encryption.xml";

    /** Tags after which we emit a newline so paragraph structure survives. */
    private static final Set<String> BLOCK_TAGS = new HashSet<>(Arrays.asList(
            "p", "div", "br", "hr", "li", "ul", "ol", "tr", "table",
            "h1", "h2", "h3", "h4", "h5", "h6",
            "blockquote", "section", "article", "header", "footer",
            "figure", "figcaption", "pre"));

    public EpubFileRepository(Application application)
    {
        super(application);
    }

    @Override
    public String extractFromStream(InputStream in) throws ExtractionException, DrmProtectedException
    {
        Map<String, byte[]> entries = new HashMap<>();
        byte[] containerBytes = null;

        try (ZipInputStream zip = new ZipInputStream(in))
        {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null)
            {
                String name = entry.getName();
                String lower = name.toLowerCase(Locale.ROOT);

                if (lower.equals(ENCRYPTION_ENTRY))
                {
                    throw new DrmProtectedException("EPUB contains META-INF/encryption.xml");
                }
                if (lower.equals(CONTAINER_ENTRY))
                {
                    containerBytes = readEntry(zip);
                }
                else if (lower.endsWith(".opf") || lower.endsWith(".xhtml")
                        || lower.endsWith(".html") || lower.endsWith(".htm"))
                {
                    entries.put(name, readEntry(zip));
                }
            }
        }
        catch (IOException e)
        {
            throw new ExtractionException("Failed to read EPUB archive", e);
        }

        String text = buildOrderedText(containerBytes, entries);
        if (text.trim().isEmpty())
        {
            throw new ExtractionException("No readable text found in EPUB");
        }
        return text;
    }

    /** Concatenates the content documents in spine order (or name order as a fallback). */
    private String buildOrderedText(byte[] containerBytes, Map<String, byte[]> entries)
    {
        List<String> orderedNames = spineOrder(containerBytes, entries);
        if (orderedNames.isEmpty())
        {
            // No usable OPF/spine: fall back to content docs in stable name order.
            orderedNames = new ArrayList<>(new TreeMap<>(contentOnly(entries)).keySet());
        }

        StringBuilder out = new StringBuilder();
        for (String name : orderedNames)
        {
            byte[] bytes = entries.get(name);
            if (bytes == null)
            {
                continue;
            }
            String text = htmlToText(new String(bytes, StandardCharsets.UTF_8));
            if (!text.isEmpty())
            {
                if (out.length() > 0)
                {
                    out.append("\n\n");
                }
                out.append(text);
            }
        }
        return out.toString();
    }

    /** Reading order from the OPF spine; empty if no OPF/spine could be resolved. */
    private List<String> spineOrder(byte[] containerBytes, Map<String, byte[]> entries)
    {
        List<String> order = new ArrayList<>();
        String opfPath = findOpfPath(containerBytes, entries);
        if (opfPath == null)
        {
            return order;
        }
        byte[] opfBytes = entries.get(opfPath);
        if (opfBytes == null)
        {
            return order;
        }

        String opfDir = directoryOf(opfPath);
        Document opf = Jsoup.parse(new String(opfBytes, StandardCharsets.UTF_8), "", Parser.xmlParser());

        Map<String, String> idToHref = new HashMap<>();
        for (Element item : opf.select("manifest item"))
        {
            idToHref.put(item.attr("id"), item.attr("href"));
        }
        for (Element itemref : opf.select("spine itemref"))
        {
            String href = idToHref.get(itemref.attr("idref"));
            if (href == null || href.isEmpty())
            {
                continue;
            }
            String resolved = resolvePath(opfDir, href);
            if (entries.containsKey(resolved))
            {
                order.add(resolved);
            }
        }
        return order;
    }

    private String findOpfPath(byte[] containerBytes, Map<String, byte[]> entries)
    {
        if (containerBytes != null)
        {
            Document container = Jsoup.parse(
                    new String(containerBytes, StandardCharsets.UTF_8), "", Parser.xmlParser());
            Element rootfile = container.selectFirst("rootfile");
            if (rootfile != null)
            {
                String fullPath = rootfile.attr("full-path");
                if (!fullPath.isEmpty())
                {
                    return fullPath;
                }
            }
        }
        // Fallback: the first .opf entry we read.
        for (String name : entries.keySet())
        {
            if (name.toLowerCase(Locale.ROOT).endsWith(".opf"))
            {
                return name;
            }
        }
        return null;
    }

    private Map<String, byte[]> contentOnly(Map<String, byte[]> entries)
    {
        Map<String, byte[]> content = new HashMap<>();
        for (Map.Entry<String, byte[]> e : entries.entrySet())
        {
            if (!e.getKey().toLowerCase(Locale.ROOT).endsWith(".opf"))
            {
                content.put(e.getKey(), e.getValue());
            }
        }
        return content;
    }

    /** Strips XHTML to plain text, keeping a newline at block-element boundaries. */
    private static String htmlToText(String html)
    {
        Document doc = Jsoup.parse(html);
        final StringBuilder sb = new StringBuilder();

        NodeTraversor.traverse(new NodeVisitor()
        {
            @Override
            public void head(Node node, int depth)
            {
                if (node instanceof TextNode)
                {
                    sb.append(((TextNode) node).text());
                }
            }

            @Override
            public void tail(Node node, int depth)
            {
                if (node instanceof Element && BLOCK_TAGS.contains(((Element) node).normalName()))
                {
                    sb.append('\n');
                }
            }
        }, doc.body() != null ? doc.body() : doc);

        // Trim whitespace hugging newlines (pretty-print artifacts) and cap blank runs.
        return sb.toString()
                .replaceAll("[ \\t\\x0B\\f\\r]*\\n[ \\t\\x0B\\f\\r]*", "\n")
                .replaceAll("\\n{3,}", "\n\n")
                .trim();
    }

    private static byte[] readEntry(ZipInputStream zip) throws IOException
    {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = zip.read(buffer)) != -1)
        {
            bos.write(buffer, 0, read);
        }
        return bos.toByteArray();
    }

    private static String directoryOf(String path)
    {
        int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(0, slash + 1) : "";
    }

    /** Resolves an href (relative to baseDir), decoding %xx and normalizing ./ and ../ */
    private static String resolvePath(String baseDir, String href)
    {
        int hash = href.indexOf('#');
        if (hash >= 0)
        {
            href = href.substring(0, hash);
        }
        href = percentDecode(href);

        String combined = baseDir.isEmpty() ? href : baseDir + href;
        Deque<String> parts = new ArrayDeque<>();
        for (String part : combined.split("/"))
        {
            if (part.isEmpty() || part.equals("."))
            {
                continue;
            }
            if (part.equals(".."))
            {
                if (!parts.isEmpty())
                {
                    parts.pollLast();
                }
            }
            else
            {
                parts.addLast(part);
            }
        }
        return String.join("/", parts);
    }

    private static String percentDecode(String value)
    {
        try
        {
            // Preserve literal '+' (URLDecoder would turn it into a space).
            return URLDecoder.decode(value.replace("+", "%2B"), "UTF-8");
        }
        catch (Exception e)
        {
            return value;
        }
    }
}
