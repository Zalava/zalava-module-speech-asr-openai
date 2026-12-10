package org.zalava.modules.speech.asr.openai;

import org.zalava.api.ZalavaServiceContract;
import org.zalava.api.ZalavaServiceDescriptor;
import org.zalava.api.ZalavaServiceFactory;
import org.zalava.api.ZalavaServiceFactoryContext;
import org.zalava.api.extensions.speech.SpeechRecognition;

/** Factory creating the OpenAI-compatible {@link SpeechRecognition} service. */
public final class OpenAiSpeechRecognitionFactory
    implements ZalavaServiceFactory<SpeechRecognition> {

  @Override
  public ZalavaServiceDescriptor descriptor() {
    return new ZalavaServiceDescriptor(
        SpeechRecognition.CONTRACT.serviceId(),
        OpenAiSpeechRecognitionZalavaModule.MODULE_ID,
        SpeechRecognition.CONTRACT.contractVersion());
  }

  @Override
  public ZalavaServiceContract<SpeechRecognition> contract() {
    return SpeechRecognition.CONTRACT;
  }

  @Override
  public SpeechRecognition create(ZalavaServiceFactoryContext context) {
    OpenAiSpeechRecognitionConfiguration configuration =
        OpenAiSpeechRecognitionConfiguration.from(context);
    return new OpenAiSpeechRecognition(configuration);
  }
}
