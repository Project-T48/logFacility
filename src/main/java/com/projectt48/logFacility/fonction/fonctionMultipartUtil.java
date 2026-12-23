package com.projectt48.logFacility.fonction;

import java.io.*;
import java.net.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.projectt48.logFacility.LogAPI.getIdApp;

public class fonctionMultipartUtil {

    private static final String LINE_FEED = "\r\n";
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    /** Longest silence accepted from the server: without it, a send could block forever */
    private static final int READ_TIMEOUT_MS = 30_000;

    private final String boundary;
    private final HttpURLConnection httpConn;
    private final OutputStream outputStream;
    private final Charset charset;

    public fonctionMultipartUtil(Charset utf8) throws IOException, URISyntaxException {
        // 1. A UUID, to guarantee a unique and standardised boundary
        this.boundary = "===ProjectT48_" + UUID.randomUUID() + "===";
        this.charset = (utf8 != null) ? utf8 : StandardCharsets.UTF_8;

        URL url = new URI(prefPlace.readPrefCommon(getIdApp()).urlSending()).toURL();
        this.httpConn = (HttpURLConnection) url.openConnection();
        this.httpConn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        this.httpConn.setReadTimeout(READ_TIMEOUT_MS);
        this.httpConn.setUseCaches(false);
        this.httpConn.setDoOutput(true); // Marks a POST method
        this.httpConn.setDoInput(true);
        this.httpConn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
        this.httpConn.setRequestProperty("User-Agent", prefPlace.readPrefCommon(getIdApp()).getHeaderSending());

        this.outputStream = httpConn.getOutputStream();
    }

    public void addFormField(String name, String value) throws IOException {
        // 2. PrintWriter removed: encoded bytes are written directly, end to end
        String sb = "--" + boundary + LINE_FEED +
                "Content-Disposition: form-data; name=\"" + name + "\"" + LINE_FEED +
                "Content-Type: text/plain; charset=" + charset.name() + LINE_FEED +
                LINE_FEED +
                value + LINE_FEED;

        outputStream.write(sb.getBytes(charset));
    }

    public void addFilePart(String fieldName, String fileName, byte[] uploadFile) throws IOException {
        String contentType = URLConnection.guessContentTypeFromName(fileName);
        if (contentType == null) {
            contentType = "application/octet-stream"; // Safeguard for an exotic extension
        }

        String header = "--" + boundary + LINE_FEED +
                "Content-Disposition: form-data; name=\"" + fieldName + "\"; filename=\"" + fileName + "\"" + LINE_FEED +
                "Content-Type: " + contentType + LINE_FEED +
                "Content-Transfer-Encoding: binary" + LINE_FEED +
                LINE_FEED;

        outputStream.write(header.getBytes(charset));

        // 3. Major optimisation: the byte array is written directly, in a single operation
        if (uploadFile != null && uploadFile.length > 0) {
            outputStream.write(uploadFile);
        }

        outputStream.write(LINE_FEED.getBytes(charset));
    }

    public void addHeaderField(String name, String value) throws IOException {
        String sb = name + ": " + value + LINE_FEED;
        outputStream.write(sb.getBytes(charset));
    }

    public List<String> finish() throws IOException {
        List<String> response = new ArrayList<>();

        // Closes the multipart protocol
        String footer = LINE_FEED + "--" + boundary + "--" + LINE_FEED;
        outputStream.write(footer.getBytes(charset));
        outputStream.flush();
        outputStream.close(); // Releases the output stream immediately

        try {
            int status = httpConn.getResponseCode();
            String statusText = httpConn.getResponseMessage();
            String url = httpConn.getURL().toString();

            if (status == HttpURLConnection.HTTP_OK) {
                // 4. Try-with-resources, so that the reader closes whatever happens
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(httpConn.getInputStream(), charset))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        response.add(line);
                    }
                }
            } else {
                throw new IOException(url + " Server returned non-OK status: " + status + " message : " + statusText);
            }
        } finally {
            // 5. Essential finally block: guarantees the socket is disconnected even on a crash
            httpConn.disconnect();
        }

        return response;
    }
}