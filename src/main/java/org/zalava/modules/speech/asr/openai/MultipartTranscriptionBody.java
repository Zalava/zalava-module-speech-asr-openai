package org.zalava.modules.speech.asr.openai;

import java.io.ByteArrayOutputStream;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Builds an RFC 7578 multipart/form-data payload for /audio/transcriptions. */
final class MultipartTranscriptionBody {

  static final String FIELD_MODEL = "model";
  static final String FIELD_LANGUAGE = "language";
  static final String FIELD_PROMPT = "prompt";
  static final String FIELD_RESPONSE_FORMAT = "response_format";
  static final String FIELD_FILE = "file";
  static final String RESPONSE_FORMAT_JSON = "json";

  private static final String CRLF = "\r\n";

  private final String boundary;
  private final List<byte[]> parts;

  private MultipartTranscriptionBody(String boundary, List<byte[]> parts) {
    this.boundary = boundary;
    this.parts = parts;
  }

  static MultipartTranscriptionBody build(
      String model,
      Optional<String> language,
      Optional<String> prompt,
      SupportedAudioFormat format,
      byte[] audioBytes) {
    String boundary = "----ZalavaAsr" + UUID.randomUUID().toString().replace("-", "");
    ByteArrayOutputStream preamble = new ByteArrayOutputStream(512);
    appendField(preamble, boundary, FIELD_MODEL, model);
    appendField(preamble, boundary, FIELD_RESPONSE_FORMAT, RESPONSE_FORMAT_JSON);
    language.ifPresent(value -> appendField(preamble, boundary, FIELD_LANGUAGE, value));
    prompt.ifPresent(value -> appendField(preamble, boundary, FIELD_PROMPT, value));
    appendFileHeader(preamble, boundary, format);
    byte[] trailer = (CRLF + "--" + boundary + "--" + CRLF).getBytes(StandardCharsets.UTF_8);
    return new MultipartTranscriptionBody(
        boundary, List.of(preamble.toByteArray(), audioBytes, trailer));
  }

  String contentType() {
    return "multipart/form-data; boundary=" + boundary;
  }

  HttpRequest.BodyPublisher bodyPublisher() {
    return HttpRequest.BodyPublishers.ofByteArrays(parts);
  }

  private static void appendField(
      ByteArrayOutputStream out, String boundary, String name, String value) {
    writeUtf8(
        out,
        "--"
            + boundary
            + CRLF
            + "Content-Disposition: form-data; name=\""
            + name
            + "\""
            + CRLF
            + CRLF
            + value
            + CRLF);
  }

  private static void appendFileHeader(
      ByteArrayOutputStream out, String boundary, SupportedAudioFormat format) {
    writeUtf8(
        out,
        "--"
            + boundary
            + CRLF
            + "Content-Disposition: form-data; name=\""
            + FIELD_FILE
            + "\"; filename=\""
            + format.fileName()
            + "\""
            + CRLF
            + "Content-Type: "
            + format.mediaType()
            + CRLF
            + CRLF);
  }

  private static void writeUtf8(ByteArrayOutputStream out, String text) {
    out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
  }
}
