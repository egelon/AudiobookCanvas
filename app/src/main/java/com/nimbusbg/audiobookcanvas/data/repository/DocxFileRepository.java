package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;

import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;

public class DocxFileRepository extends BaseDocumentRepository
{
    private static final String DOCUMENT_ENTRY = "word/document.xml";

    public DocxFileRepository(Application application)
    {
        super(application);
    }

    @Override
    public String extractFromStream(InputStream in) throws ExtractionException
    {
        byte[] documentXml = null;
        try (ZipInputStream zip = new ZipInputStream(in))
        {
            ZipEntry entry;
            byte[] chunk = new byte[8192];
            while ((entry = zip.getNextEntry()) != null)
            {
                if (DOCUMENT_ENTRY.equalsIgnoreCase(entry.getName()))
                {
                    ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                    int read;
                    while ((read = zip.read(chunk)) != -1)
                    {
                        buffer.write(chunk, 0, read);
                    }
                    documentXml = buffer.toByteArray();
                    break;
                }
            }
        }
        catch (IOException e)
        {
            throw new ExtractionException("Failed to read DOCX archive", e);
        }

        if (documentXml == null)
        {
            throw new ExtractionException("DOCX has no word/document.xml (corrupt or password-protected)");
        }

        try
        {
            SAXParserFactory factory = SAXParserFactory.newInstance();
            factory.setNamespaceAware(true);
            SAXParser parser = factory.newSAXParser();
            DocxTextHandler handler = new DocxTextHandler();
            parser.parse(new InputSource(new ByteArrayInputStream(documentXml)), handler);
            String text = handler.getText().trim();
            if (text.isEmpty())
            {
                throw new ExtractionException("No readable text found in DOCX");
            }
            return text;
        }
        catch (ParserConfigurationException | SAXException | IOException e)
        {
            throw new ExtractionException("Failed to parse DOCX XML", e);
        }
    }

    private static class DocxTextHandler extends DefaultHandler
    {
        private final StringBuilder out = new StringBuilder();
        private boolean inText = false;

        @Override
        public void startElement(String uri, String localName, String qName, Attributes attributes)
        {
            if ("t".equals(localName))
            {
                inText = true;
            }
            else if ("tab".equals(localName))
            {
                // Tabs carry spacing between runs; collapse to a space so words don't join.
                out.append(' ');
            }
            else if ("br".equals(localName) || "cr".equals(localName))
            {
                // Explicit line / page breaks become newlines.
                out.append('\n');
            }
        }

        @Override
        public void characters(char[] ch, int start, int length)
        {
            if (inText)
            {
                out.append(ch, start, length);
            }
        }

        @Override
        public void endElement(String uri, String localName, String qName)
        {
            if ("t".equals(localName))
            {
                inText = false;
            }
            else if ("p".equals(localName))
            {
                out.append("\n");
            }
        }

        String getText()
        {
            return out.toString();
        }
    }
}
