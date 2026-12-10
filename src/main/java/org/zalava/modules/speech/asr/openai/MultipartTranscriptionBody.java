package org.zalava.modules.speech.asr.openai;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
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
  private final byte[] payload;

  private MultipartTranscriptionBody(String boundary, byte[] payload) {
    this.boundary = boundary;
    this.payload = payload;
  }

  static MultipartTranscriptionBody build(
      String model,
      Optional<String> language,
      Optional<String> prompt,
      SupportedAudioFormat format,
      byte[] audioBytes) {
    String boundary = "----ZalavaAsr" + UUID.randomUUID().toString().replace("-", "");
    ByteArrayOutputStream out = new ByteArrayOutputStream(audioBytes.length + 512);
    appendField(out, boundary, FIELD_MODEL, model);
    appendField(out, boundary, FIELD_RESPONSE_FORMAT, RESPONSE_FORMAT_JSON);
    language.ifPresent(value -> appendField(out, boundary, FIELD_LANGUAGE, value));
    prompt.ifPresent(value -> appendField(out, boundary, FIELD_PROMPT, value));
    appendFile(out, boundary, format, audioBytes);
    writeUtf8(out, "--" + boundary + "--" + CRLF);
    return new MultipartTranscriptionBody(boundary, out.toByteArray());
  }

  String contentType() {
    return "multipart/form-data; boundary=" + boundary;
  }

  byte[] payload() {
    return payload;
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

  private static void appendFile(
      ByteArrayOutputStream out, String boundary, SupportedAudioFormat format, byte[] audioBytes) {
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
    out.writeBytes(audioBytes);
    writeUtf8(out, CRLF);
  }

  private static void writeUtf8(ByteArrayOutputStream out, String text) {
    out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
  }
}
