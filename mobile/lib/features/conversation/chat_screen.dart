import 'package:flutter/material.dart';

import '../../core/app_language.dart';
import '../../core/app_theme.dart';
import '../../core/backend_api.dart';
import '../../core/saarthi_bridge.dart';

enum VoiceFallbackKind { wisprFailed, androidSpeechFailed }

class ChatMessage {
  const ChatMessage({
    required this.isUser,
    required this.text,
    this.plan,
    this.sttProvider,
    this.fallbackKind,
  });

  final bool isUser;
  final String text;
  final GuidancePlan? plan;
  final String? sttProvider;
  final VoiceFallbackKind? fallbackKind;
}

/// Message Chat + Plan & Confirm screen (Panels 2 & 3 of mockup).
/// Supports typing messages, quick suggestions, Wispr-primary voice toggle,
/// explicit user-opt-in Android speech fallback, and "Start Guidance".
class ChatScreen extends StatefulWidget {
  const ChatScreen({
    super.key,
    this.initialPrompt,
    this.startListening = false,
    this.api,
  });

  final String? initialPrompt;
  final bool startListening;
  final SaarthiBackendApi? api;

  @override
  State<ChatScreen> createState() => _ChatScreenState();
}

class _ChatScreenState extends State<ChatScreen> {
  final TextEditingController _controller = TextEditingController();
  final FocusNode _inputFocusNode = FocusNode();
  final ScrollController _scrollController = ScrollController();
  late final SaarthiBackendApi _api = widget.api ?? SaarthiBackendApi.shared;
  final List<ChatMessage> _messages = [];
  bool _sending = false;
  bool _listening = false;
  String _listeningProvider = 'wispr';

  @override
  void initState() {
    super.initState();
    _listening = widget.startListening;
    SaarthiBridge.setVoiceCallbacks(
      onState: (state) {
        if (!mounted) return;
        setState(() {
          _listening = state == 'LISTENING' || state == 'REPROMPT';
        });
      },
      onTranscript: (text, _, provider) {
        if (!mounted) return;
        setState(() => _listening = false);
        _sendMessage(text, sttProvider: provider ?? _listeningProvider);
      },
      onError: (code, provider) {
        if (!mounted) return;
        setState(() => _listening = false);
        _addVoiceErrorMessage(code, provider: provider ?? _listeningProvider);
      },
    );
    if (widget.startListening) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        _startVoice();
      });
    }
    if (widget.initialPrompt != null && widget.initialPrompt!.trim().isNotEmpty) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        _sendMessage(widget.initialPrompt!);
      });
    }
  }

  @override
  void dispose() {
    SaarthiBridge.setVoiceCallbacks();
    if (_listening) {
      SaarthiBridge.stopVoice();
    }
    _inputFocusNode.dispose();
    _scrollController.dispose();
    _controller.dispose();
    super.dispose();
  }

  void _scrollToBottom() {
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!_scrollController.hasClients) return;
      _scrollController.jumpTo(_scrollController.position.maxScrollExtent);
    });
  }

  Future<void> _startVoice() async {
    if (_sending) return;
    setState(() {
      _listening = true;
      _listeningProvider = 'wispr';
    });
    await _api.ensureReady();
    if (!mounted || !_listening) return;
    final started = await SaarthiBridge.startVoice(
      language: appLanguage.value,
      backendUrl: _api.activeBase,
      deviceJwt: _api.deviceJwt,
    );
    if (!mounted) return;
    if (!started) {
      setState(() => _listening = false);
      _addVoiceErrorMessage('WISPR_UNAVAILABLE', provider: 'wispr');
    }
  }

  Future<void> _startAndroidFallbackVoice() async {
    if (_sending) return;
    setState(() {
      _listening = true;
      _listeningProvider = 'android_speech';
    });
    final started = await SaarthiBridge.startAndroidFallbackVoice(
      language: appLanguage.value,
    );
    if (!mounted) return;
    if (!started) {
      setState(() => _listening = false);
      _addVoiceErrorMessage('ANDROID_SPEECH_UNAVAILABLE', provider: 'android_speech');
    }
  }

  Future<void> _stopVoice() async {
    setState(() => _listening = false);
    await SaarthiBridge.stopVoice();
  }

  void _focusTextInput() {
    _inputFocusNode.requestFocus();
  }

  void _addVoiceErrorMessage(String code, {String provider = 'wispr'}) {
    final lang = appLanguage.value;
    final isAndroidSpeech = provider == 'android_speech';
    final disclosure = pickLang(
      lang,
      en: "Android voice input uses your device's speech service and may have different privacy or offline behavior.",
      ta: 'Android குரல் உள்ளீடு உங்கள் சாதனத்தின் பேச்சு சேவையைப் பயன்படுத்துகிறது; இதன் தனியுரிமை மற்றும் ஆஃப்லைன் செயல்பாடு மாறுபடலாம்.',
      hi: 'Android वॉइस इनपुट आपके फ़ोन की स्पीच सेवा का उपयोग करता है, जिसकी गोपनीयता और ऑफ़लाइन व्यवहार अलग हो सकता है।',
    );
    final body = switch (code) {
      'RECORD_AUDIO_DENIED' => pickLang(
          lang,
          en: 'Microphone permission is off. Allow microphone access in Settings, or type your message below.',
          ta: 'மைக்ரோஃபோன் அனுமதி இல்லை. அமைப்புகளில் அனுமதிக்கவும் அல்லது கீழே தட்டச்சு செய்யவும்.',
          hi: 'माइक्रोफ़ोन अनुमति बंद है। सेटिंग्स में अनुमति दें या नीचे लिखें।',
        ),
      'ANDROID_SPEECH_UNAVAILABLE' => pickLang(
          lang,
          en: 'Android voice input is unavailable on this device. You can retry Wispr Flow, retry Android voice input, or type instead.',
          ta: 'இந்தச் சாதனத்தில் Android குரல் உள்ளீடு கிடைக்கவில்லை. Wispr Flow-ஐ மீண்டும் முயற்சிக்கலாம் அல்லது தட்டச்சு செய்யலாம்.',
          hi: 'इस फ़ोन पर Android वॉइस इनपुट उपलब्ध नहीं है। आप Wispr Flow फिर आज़मा सकते हैं या लिख सकते हैं।',
        ),
      'ANDROID_SPEECH_NO_MATCH' || 'ANDROID_SPEECH_NETWORK_ERROR' || 'ANDROID_SPEECH_FAILED' => pickLang(
          lang,
          en: "Android voice input couldn't complete that request. You can retry Android voice input, retry Wispr Flow, or type instead.",
          ta: 'Android குரல் உள்ளீடு முழுமையடையவில்லை. மீண்டும் முயற்சிக்கலாம், Wispr Flow-ஐ முயற்சிக்கலாம் அல்லது தட்டச்சு செய்யலாம்.',
          hi: 'Android वॉइस इनपुट पूरा नहीं हो सका। आप फिर से कोशिश कर सकते हैं, Wispr Flow चुनें या लिखें।',
        ),
      'NO_SPEECH' || 'EMPTY_TRANSCRIPT' || 'ACCIDENTAL_TAP' || 'SILENT_MIC' =>
        "${pickLang(lang, en: "Wispr Flow didn't catch that. Choose an option below:", ta: 'Wispr Flow-க்கு சரியாகக் கேட்கவில்லை. கீழே ஒன்றைத் தேர்ந்தெடுக்கவும்:', hi: 'Wispr Flow को आवाज़ साफ नहीं मिली। नीचे विकल्प चुनें:')}\n\n$disclosure",
      _ => isAndroidSpeech
          ? pickLang(
              lang,
              en: "Android voice input couldn't finish. Retry below, switch back to Wispr Flow, or type instead.",
              ta: 'Android குரல் உள்ளீடு முடியவில்லை. மீண்டும் முயற்சிக்கவும் அல்லது தட்டச்சு செய்யவும்.',
              hi: 'Android वॉइस इनपुट पूरा नहीं हुआ। फिर कोशिश करें, Wispr Flow चुनें या लिखें।',
            )
          : "${pickLang(lang, en: "Wispr Flow couldn't connect or finish right now.", ta: 'Wispr Flow இப்போது இணைக்க முடியவில்லை.', hi: 'Wispr Flow अभी जुड़ नहीं सका या पूरा नहीं हो सका।')}\n\n$disclosure",
    };

    setState(() {
      _messages.add(
        ChatMessage(
          isUser: false,
          text: body,
          fallbackKind: isAndroidSpeech
              ? VoiceFallbackKind.androidSpeechFailed
              : VoiceFallbackKind.wisprFailed,
        ),
      );
    });
    _scrollToBottom();
  }

  Future<void> _sendMessage(String raw, {String? sttProvider}) async {
    final text = raw.trim();
    if (text.isEmpty || _sending) return;
    _controller.clear();
    final lang = appLanguage.value;

    setState(() {
      _messages.add(ChatMessage(isUser: true, text: text, sttProvider: sttProvider));
      _sending = true;
    });
    _scrollToBottom();

    final plan = await _api.sendUtterance(text, lang, sttProvider: sttProvider);
    if (!mounted) return;
    setState(() {
      _sending = false;
      _messages.add(
        ChatMessage(
          isUser: false,
          text: plan.replyText,
          plan: plan.steps.isNotEmpty ? plan : null,
        ),
      );
    });
    _scrollToBottom();
  }

  Future<void> _startFloatingGuidance(GuidancePlan plan) async {
    final started = await SaarthiBridge.startGuidance(
      steps: plan.steps.map((s) => s.toMap()).toList(),
      language: appLanguage.value,
      completionText: plan.completionText,
      packageName: plan.appPackage,
      launchTargetOnStart: plan.launchTargetOnStart,
      backendUrl: _api.activeBase,
      sessionId: _api.sessionId,
      deviceJwt: _api.deviceJwt,
      eventSeq: _api.eventSeq,
    );
    if (!mounted) return;
    if (!started) {
      final lang = appLanguage.value;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(
            pickLang(
              lang,
              en: 'Enable Accessibility or Display over other apps so Saarthi can float outside.',
              ta: 'வெளியில் மிதக்கும் வழிகாட்டி தெரிய Accessibility அல்லது Overlay அனுமதி அளிக்கவும்.',
              hi: 'ऐप के बाहर फ़्लोटिंग गाइड दिखाने के लिए Accessibility या Overlay अनुमति चालू करें।',
            ),
          ),
          action: SnackBarAction(
            label: pickLang(lang, en: 'Enable', ta: 'இயக்கு', hi: 'चालू करें'),
            onPressed: () => SaarthiBridge.openOverlaySettings(),
          ),
        ),
      );
    }
  }

  @override
  Widget build(BuildContext context) {
    return ValueListenableBuilder<AppLanguage>(
      valueListenable: appLanguage,
      builder: (context, lang, _) {
        final title = pickLang(lang, en: 'Saarthi Chat', ta: 'சாரதி உரையாடல்', hi: 'सारथी चैट');
        final hint = pickLang(
          lang,
          en: 'Type your message…',
          ta: 'உங்கள் செய்தியை தட்டச்சு செய்யவும்…',
          hi: 'अपना संदेश लिखें…',
        );
        final quickPrompts = [
          pickLang(lang, en: 'Increase WhatsApp font size', ta: 'WhatsApp எழுத்து அளவு பெரிதாக்கு', hi: 'WhatsApp फ़ॉन्ट बड़ा करें'),
          pickLang(lang, en: 'Turn on Wi-Fi', ta: 'Wi-Fi இயக்கவும்', hi: 'वाई-फ़ाई चालू करें'),
          pickLang(lang, en: 'Increase phone text size', ta: 'போன் எழுத்து அளவு பெரிதாக்கு', hi: 'फ़ोन टेक्स्ट बड़ा करें'),
        ];

        return Scaffold(
          appBar: AppBar(
            title: Row(
              children: [
                const CircleAvatar(
                  radius: 14,
                  backgroundColor: SaarthiColors.amberGlow,
                  child: Text('✦', style: TextStyle(color: Colors.white, fontSize: 14)),
                ),
                const SizedBox(width: 8),
                Text(title),
              ],
            ),
          ),
          body: Column(
            children: [
              if (_listening)
                Container(
                  width: double.infinity,
                  margin: const EdgeInsets.symmetric(horizontal: 16, vertical: 6),
                  padding: const EdgeInsets.all(14),
                  decoration: BoxDecoration(
                    color: SaarthiColors.cardWarm,
                    borderRadius: BorderRadius.circular(18),
                    border: Border.all(color: SaarthiColors.peachBorder),
                  ),
                  child: Row(
                    children: [
                      const Icon(Icons.graphic_eq, color: SaarthiColors.amberGlow, size: 28),
                      const SizedBox(width: 12),
                      Expanded(
                        child: Text(
                          _listeningProvider == 'android_speech'
                              ? pickLang(
                                  lang,
                                  en: 'Listening via Android voice input… or type below',
                                  ta: 'Android குரல் மூலம் கேட்கிறேன்… அல்லது தட்டச்சு செய்யவும்',
                                  hi: 'Android वॉइस से सुन रहा हूँ… या नीचे लिखें',
                                )
                              : pickLang(
                                  lang,
                                  en: 'Listening via Wispr Flow… or type below',
                                  ta: 'Wispr Flow மூலம் கேட்கிறேன்… அல்லது தட்டச்சு செய்யவும்',
                                  hi: 'Wispr Flow से सुन रहा हूँ… या नीचे लिखें',
                                ),
                          style: const TextStyle(fontSize: 16),
                        ),
                      ),
                      IconButton(
                        icon: const Icon(Icons.close),
                        onPressed: _stopVoice,
                      ),
                    ],
                  ),
                ),
              Expanded(
                child: _messages.isEmpty
                    ? ListView(
                        padding: const EdgeInsets.all(20),
                        children: [
                          Text(
                            pickLang(
                              lang,
                              en: 'Ask Saarthi by message or voice:',
                              ta: 'செய்தி அல்லது குரல் மூலம் கேளுங்கள்:',
                              hi: 'संदेश लिखकर या बोलकर पूछें:',
                            ),
                            style: const TextStyle(fontSize: 18, fontWeight: FontWeight.w600),
                          ),
                          const SizedBox(height: 12),
                          ...quickPrompts.map(
                            (p) => Padding(
                              padding: const EdgeInsets.only(bottom: 8),
                              child: ActionChip(
                                label: Text(p, style: const TextStyle(fontSize: 16)),
                                backgroundColor: SaarthiColors.cardWarm,
                                onPressed: () => _sendMessage(p),
                              ),
                            ),
                          ),
                        ],
                      )
                    : ListView.builder(
                        controller: _scrollController,
                        padding: const EdgeInsets.all(16),
                        itemCount: _messages.length + (_sending ? 1 : 0),
                        itemBuilder: (context, index) {
                          if (_sending && index == _messages.length) {
                            return const Padding(
                              padding: EdgeInsets.all(8),
                              child: Align(
                                alignment: Alignment.centerLeft,
                                child: CircularProgressIndicator(),
                              ),
                            );
                          }
                          final msg = _messages[index];
                          return _MessageBubble(
                            msg: msg,
                            lang: lang,
                            onStartGuidance: _startFloatingGuidance,
                            onRetryWispr: _startVoice,
                            onTryAndroidSpeech: _startAndroidFallbackVoice,
                            onTypeInstead: _focusTextInput,
                          );
                        },
                      ),
              ),
              SafeArea(
                top: false,
                child: Container(
                  padding: const EdgeInsets.fromLTRB(12, 8, 12, 12),
                  decoration: const BoxDecoration(
                    color: Colors.white,
                    border: Border(top: BorderSide(color: SaarthiColors.peachBorder)),
                  ),
                  child: Row(
                    children: [
                      IconButton.filledTonal(
                        onPressed: _listening ? _stopVoice : _startVoice,
                        icon: Icon(_listening ? Icons.mic : Icons.mic_none),
                        style: IconButton.styleFrom(
                          backgroundColor: _listening ? SaarthiColors.amberGlow : SaarthiColors.peachSoft,
                          foregroundColor: _listening ? Colors.white : SaarthiColors.terracotta,
                        ),
                      ),
                      const SizedBox(width: 8),
                      Expanded(
                        child: TextField(
                          controller: _controller,
                          focusNode: _inputFocusNode,
                          textInputAction: TextInputAction.send,
                          onSubmitted: _sendMessage,
                          decoration: InputDecoration(
                            hintText: hint,
                            filled: true,
                            fillColor: SaarthiColors.creamBg,
                            border: OutlineInputBorder(
                              borderRadius: BorderRadius.circular(24),
                              borderSide: BorderSide.none,
                            ),
                            contentPadding: const EdgeInsets.symmetric(horizontal: 16, vertical: 10),
                          ),
                        ),
                      ),
                      const SizedBox(width: 8),
                      IconButton.filled(
                        onPressed: () => _sendMessage(_controller.text),
                        icon: const Icon(Icons.send),
                        style: IconButton.styleFrom(
                          backgroundColor: SaarthiColors.terracotta,
                          foregroundColor: Colors.white,
                        ),
                      ),
                    ],
                  ),
                ),
              ),
            ],
          ),
        );
      },
    );
  }
}

class _MessageBubble extends StatelessWidget {
  const _MessageBubble({
    required this.msg,
    required this.lang,
    required this.onStartGuidance,
    required this.onRetryWispr,
    required this.onTryAndroidSpeech,
    required this.onTypeInstead,
  });

  final ChatMessage msg;
  final AppLanguage lang;
  final ValueChanged<GuidancePlan> onStartGuidance;
  final VoidCallback onRetryWispr;
  final VoidCallback onTryAndroidSpeech;
  final VoidCallback onTypeInstead;

  @override
  Widget build(BuildContext context) {
    final align = msg.isUser ? Alignment.centerRight : Alignment.centerLeft;
    final bg = msg.isUser ? SaarthiColors.terracotta : Colors.white;
    final fg = msg.isUser ? Colors.white : SaarthiColors.inkDark;

    return Align(
      alignment: align,
      child: Container(
        constraints: BoxConstraints(maxWidth: MediaQuery.of(context).size.width * 0.85),
        margin: const EdgeInsets.only(bottom: 12),
        padding: const EdgeInsets.all(14),
        decoration: BoxDecoration(
          color: bg,
          borderRadius: BorderRadius.circular(18),
          border: msg.isUser ? null : Border.all(color: SaarthiColors.peachBorder),
        ),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(msg.text, style: TextStyle(color: fg, fontSize: 17)),
            if (msg.isUser && msg.sttProvider != null) ...[
              const SizedBox(height: 4),
              Text(
                msg.sttProvider == 'android_speech'
                    ? pickLang(lang, en: 'Via Android voice input', ta: 'Android குரல் மூலம்', hi: 'Android वॉइस से')
                    : pickLang(lang, en: 'Via Wispr Flow', ta: 'Wispr Flow மூலம்', hi: 'Wispr Flow से'),
                style: TextStyle(color: fg.withValues(alpha: 0.8), fontSize: 12),
              ),
            ],
            if (msg.fallbackKind != null) ...[
              const SizedBox(height: 12),
              Wrap(
                spacing: 8,
                runSpacing: 8,
                children: [
                  if (msg.fallbackKind == VoiceFallbackKind.wisprFailed) ...[
                    FilledButton.tonal(
                      onPressed: onTryAndroidSpeech,
                      child: Text(
                        pickLang(
                          lang,
                          en: 'Try Android voice input',
                          ta: 'Android குரல் உள்ளீட்டை முயற்சிக்கவும்',
                          hi: 'Android वॉइस आज़माएँ',
                        ),
                      ),
                    ),
                    OutlinedButton(
                      onPressed: onRetryWispr,
                      child: Text(
                        pickLang(
                          lang,
                          en: 'Retry Wispr Flow',
                          ta: 'Wispr Flow மீண்டும் முயற்சிக்கவும்',
                          hi: 'Wispr Flow फिर कोशिश करें',
                        ),
                      ),
                    ),
                  ] else ...[
                    FilledButton.tonal(
                      onPressed: onRetryWispr,
                      child: Text(
                        pickLang(
                          lang,
                          en: 'Retry Wispr Flow',
                          ta: 'Wispr Flow மீண்டும் முயற்சிக்கவும்',
                          hi: 'Wispr Flow फिर कोशिश करें',
                        ),
                      ),
                    ),
                    OutlinedButton(
                      onPressed: onTryAndroidSpeech,
                      child: Text(
                        pickLang(
                          lang,
                          en: 'Try Android voice input',
                          ta: 'Android குரல் உள்ளீட்டை முயற்சிக்கவும்',
                          hi: 'Android वॉइस आज़माएँ',
                        ),
                      ),
                    ),
                  ],
                  TextButton(
                    onPressed: onTypeInstead,
                    child: Text(
                      pickLang(
                        lang,
                        en: 'Type instead',
                        ta: 'பதிலாக தட்டச்சு செய்யவும்',
                        hi: 'लिखकर पूछें',
                      ),
                    ),
                  ),
                ],
              ),
            ],
            if (msg.plan != null) ...[
              const Divider(height: 20),
              Text(
                pickLang(
                  lang,
                  en: "Here's what we'll do:",
                  ta: 'நாம் செய்யப்போகும் படிகள்:',
                  hi: 'हम ये कदम उठाएँगे:',
                ),
                style: const TextStyle(fontWeight: FontWeight.bold, fontSize: 16),
              ),
              const SizedBox(height: 8),
              ...msg.plan!.steps.asMap().entries.map((entry) {
                final idx = entry.key + 1;
                final step = entry.value;
                return Padding(
                  padding: const EdgeInsets.only(bottom: 6),
                  child: Row(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      CircleAvatar(
                        radius: 11,
                        backgroundColor: SaarthiColors.peachSoft,
                        child: Text(
                          '$idx',
                          style: const TextStyle(
                            fontSize: 12,
                            fontWeight: FontWeight.bold,
                            color: SaarthiColors.terracotta,
                          ),
                        ),
                      ),
                      const SizedBox(width: 8),
                      Expanded(child: Text(step.caption, style: const TextStyle(fontSize: 15))),
                    ],
                  ),
                );
              }),
              const SizedBox(height: 10),
              SizedBox(
                width: double.infinity,
                child: FilledButton.icon(
                  onPressed: () => onStartGuidance(msg.plan!),
                  icon: const Icon(Icons.play_arrow_rounded),
                  label: Text(
                    pickLang(
                      lang,
                      en: 'Start Guidance',
                      ta: 'வழிகாட்டுதலைத் தொடங்கு',
                      hi: 'गाइड शुरू करें',
                    ),
                  ),
                ),
              ),
            ],
          ],
        ),
      ),
    );
  }
}
