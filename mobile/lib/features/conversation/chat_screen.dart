import 'dart:async';

import 'package:flutter/material.dart';

import '../../core/app_language.dart';
import '../../core/app_theme.dart';
import '../../core/backend_api.dart';
import '../../core/saarthi_bridge.dart';

/// Turns a raw step caption ("⋮ → More options", "Settings") into a friendly instruction
/// ("Tap the three dots at the top right", "Tap Settings"). Display only.
String naturalStepText(String caption, AppLanguage lang) {
  var text = caption.replaceAll(RegExp(r'[⋮⁝︙]'), '').replaceAll(RegExp(r'\s*(→|->|>)\s*'), ' ').trim();
  final lower = text.toLowerCase();
  if (lower == 'more options' || lower == 'menu' || caption.contains('⋮')) {
    return pickLang(lang,
        en: 'Tap the three dots at the top right',
        ta: 'மேலே வலதுபுறம் உள்ள மூன்று புள்ளிகளைத் தட்டவும்',
        hi: 'ऊपर दाईं ओर तीन बिंदुओं पर दबाएँ');
  }
  final hasVerb = RegExp(
    r"^(tap|open|turn|choose|select|type|scroll|press|go|pick|swipe|long press|hold)(\s|$)",
    caseSensitive: false,
  ).hasMatch(text);
  if (hasVerb || text.isEmpty) return text;
  return pickLang(lang, en: 'Tap $text', ta: '$text தட்டவும்', hi: '$text पर दबाएँ');
}

class ChatMessage {
  const ChatMessage({
    required this.isUser,
    required this.text,
    this.plan,
    this.chips = const [],
  });

  final bool isUser;
  final String text;
  final GuidancePlan? plan;
  final List<String> chips;
}

/// Message Chat + Plan & Confirm screen (Panels 2 & 3 of mockup).
/// Supports typing messages, quick suggestions, voice toggle, and "Start Guidance".
class ChatScreen extends StatefulWidget {
  const ChatScreen({
    super.key,
    this.initialPrompt,
    this.startListening = false,
    this.connectivityChecker,
    this.backendApi,
  });

  final String? initialPrompt;
  final bool startListening;
  final Future<bool> Function()? connectivityChecker;
  final SaarthiBackendApi? backendApi;

  @override
  State<ChatScreen> createState() => _ChatScreenState();
}

class _ChatScreenState extends State<ChatScreen> with WidgetsBindingObserver {
  final TextEditingController _controller = TextEditingController();
  late final SaarthiBackendApi _api = widget.backendApi ?? SaarthiBackendApi.shared;
  final List<ChatMessage> _messages = [];
  bool _sending = false;

  /// Conversation mode: after Saarthi speaks a reply that needs an answer, it listens again.
  bool _voiceMode = false;
  bool _transcribing = false;
  bool _listening = false;

  /// Same limit as the native ControlGrammar: longer utterances are never control commands.
  static const _maxCommandWords = 4;
  bool _isOffline = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    unawaited(_api.prewarmSession(appLanguage.value));
    if (widget.initialPrompt != null && widget.initialPrompt!.trim().isNotEmpty) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        _sendMessage(widget.initialPrompt!);
      });
    }
    if (widget.startListening) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        _startVoiceOrOffline();
      });
    }
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      unawaited(_api.onAppResumed(appLanguage.value));
    }
  }

  Future<void> _startVoiceOrOffline() async {
    final online =
        await (widget.connectivityChecker?.call() ?? SaarthiBridge.isOnline());
    if (!mounted) return;
    if (!online) {
      setState(() {
        _listening = false;
        _isOffline = true;
      });
      await SaarthiBridge.playOfflineVoicePrompt(appLanguage.value);
      return;
    }
    setState(() {
      _isOffline = false;
      _listening = true;
      _voiceMode = true;
    });
    await _listenOnce();
  }

  /// Records one utterance, transcribes it with Groq (via backend) and sends it.
  Future<void> _listenOnce() async {
    final lang = appLanguage.value;
    final wav = await SaarthiBridge.recordVoiceClip();
    if (!mounted) return;
    if (!_listening) return; // user cancelled
    if (wav == null) {
      setState(() {
        _listening = false;
        _voiceMode = false;
      });
      return;
    }
    setState(() => _transcribing = true);
    final text = await _api.transcribeVoice(wav, lang);
    if (!mounted) return;
    setState(() {
      _transcribing = false;
      _listening = false;
    });
    if (text == null) {
      _voiceMode = false;
      final msg = pickLang(
        lang,
        en: "Sorry, I couldn't hear that. Please tap the mic and try again.",
        ta: 'மன்னிக்கவும், கேட்கவில்லை. மைக்கை தட்டி மீண்டும் சொல்லுங்கள்.',
        hi: 'माफ़ कीजिए, सुनाई नहीं दिया। माइक दबाकर फिर से बोलिए।',
      );
      setState(() => _messages.add(ChatMessage(isUser: false, text: msg)));
      await SaarthiBridge.speakAndWait(msg, lang.code);
      return;
    }
    await _sendMessage(text, fromVoice: true);
  }

  Future<void> _launchPlanGuidance(GuidancePlan plan) async {
    if (plan.appPackage != null && plan.launchTargetOnStart) {
      if (plan.steps.isNotEmpty) {
        final started = await _startFloatingGuidance(plan);
        if (!started && mounted) {
          await SaarthiBridge.launchPackage(plan.appPackage!);
        }
      } else {
        await SaarthiBridge.launchPackage(plan.appPackage!);
      }
    }
  }

  void _openOfflinePlan(String prompt) {
    final lang = appLanguage.value;
    final plan = _api.offlinePlanFor(prompt, lang);
    setState(() {
      _isOffline = false;
      _messages.add(ChatMessage(isUser: true, text: prompt));
      _messages.add(
        ChatMessage(
          isUser: false,
          text: plan.replyText,
          plan: plan.steps.isNotEmpty ? plan : null,
          chips: plan.steps.isEmpty ? plan.chips : const [],
        ),
      );
    });
    unawaited(_launchPlanGuidance(plan));
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _controller.dispose();
    super.dispose();
  }

  Future<void> _sendMessage(String raw, {bool fromVoice = false}) async {
    final text = raw.trim();
    if (text.isEmpty || _sending) return;
    _controller.clear();
    final lang = appLanguage.value;

    // During an active guide, short utterances may be control commands for the overlay
    // ("show me again", "repeat", "back", "stop"). Handled ones never reach the backend.
    if (text.split(RegExp(r'\s+')).length <= _maxCommandWords &&
        await SaarthiBridge.handleVoiceCommand(text)) {
      return;
    }

    setState(() {
      _messages.add(ChatMessage(isUser: true, text: text));
      _sending = true;
    });

    Timer? preparingTimer;
    if (!_api.isInUnreachableCooldown) {
      preparingTimer = Timer(const Duration(milliseconds: 120), () {
        if (!mounted || !_sending) return;
        unawaited(
          SaarthiBridge.showPreparingGuide(
            caption: pickLang(
              lang,
              en: 'Preparing your step-by-step guide…',
              ta: 'உங்கள் வழிகாட்டியை தயார் செய்கிறேன்…',
              hi: 'आपकी गाइड तैयार कर रहा हूँ…',
            ),
            language: lang,
          ),
        );
      });
    }

    final GuidancePlan plan;
    try {
      plan = await _api.sendUtterance(text, lang);
    } finally {
      preparingTimer?.cancel();
    }
    if (!mounted) return;
    setState(() {
      _sending = false;
      _messages.add(
        ChatMessage(
          isUser: false,
          text: plan.replyText,
          plan: plan.steps.isNotEmpty ? plan : null,
          chips: plan.steps.isEmpty ? plan.chips : const [],
        ),
      );
    });
    if (fromVoice && plan.replyText.trim().isNotEmpty) {
      await SaarthiBridge.speakAndWait(plan.replyText, lang.code);
      if (!mounted) return;
      // Keep the conversation going when Saarthi asked something back; a guide takes over
      // the screen otherwise and the floating orb handles further voice.
      if (_voiceMode && plan.steps.isEmpty) {
        setState(() => _listening = true);
        await _listenOnce();
        return;
      }
      _voiceMode = false;
    }
    await _launchPlanGuidance(plan);
  }

  Future<bool> _startFloatingGuidance(GuidancePlan plan) async {
    final started = await SaarthiBridge.startGuidance(
      steps: plan.steps.map((s) => s.toMap()).toList(),
      language: appLanguage.value,
      completionText: plan.completionText,
      packageName: plan.appPackage,
      settingsAction: plan.settingsAction,
      launchTargetOnStart: plan.launchTargetOnStart,
      liveAgentMode: plan.isLiveAgent,
      backendUrl: _api.activeBase,
      sessionId: _api.sessionId,
      deviceJwt: _api.deviceJwt,
      eventSeq: _api.eventSeq,
      goalPost: plan.goalPost,
      appVersionRange: plan.appVersionRange,
    );
    if (!mounted) return started;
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
    return started;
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
          pickLang(lang, en: 'Turn on Bluetooth', ta: 'Bluetooth இயக்கவும்', hi: 'ब्लूटूथ चालू करें'),
          pickLang(lang, en: 'Turn on captions in YouTube', ta: 'YouTube captions இயக்கவும்', hi: 'YouTube कैप्शन चालू करें'),
          pickLang(lang, en: 'Send a photo on WhatsApp', ta: 'WhatsApp-ல் புகைப்படம் அனுப்பு', hi: 'WhatsApp पर फोटो भेजें'),
        ];

        return Scaffold(
          appBar: AppBar(
            title: Row(
              children: [
                const CircleAvatar(
                  radius: 14,
                  backgroundColor: SaarthiColors.amberGlow,
                  child: Icon(Icons.auto_awesome_rounded, color: Colors.white, size: 16),
                ),
                const SizedBox(width: 8),
                Text(title),
              ],
            ),
          ),
          body: Column(
            children: [
              if (_api.status == BackendStatus.degraded ||
                  _api.status == BackendStatus.rateLimited)
                Container(
                  width: double.infinity,
                  margin: const EdgeInsets.fromLTRB(16, 8, 16, 4),
                  padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
                  decoration: BoxDecoration(
                    color: SaarthiColors.peachSoft,
                    borderRadius: BorderRadius.circular(12),
                    border: Border.all(color: SaarthiColors.peachBorder),
                  ),
                  child: Text(
                    _api.status == BackendStatus.rateLimited
                        ? pickLang(
                            lang,
                            en: 'AI is busy — quick guide mode is active',
                            ta: 'AI பிஸியாக உள்ளது — விரைவு வழிகாட்டி முறை செயல்படுகிறது',
                            hi: 'AI व्यस्त है — क्विक गाइड मोड सक्रिय है',
                          )
                        : pickLang(
                            lang,
                            en: 'Quick guide mode (AI unavailable right now)',
                            ta: 'விரைவு வழிகாட்டி முறை (AI இப்போது கிடைக்கவில்லை)',
                            hi: 'क्विक गाइड मोड (AI अभी उपलब्ध नहीं है)',
                          ),
                    style: const TextStyle(fontSize: 12, color: SaarthiColors.inkDark),
                  ),
                ),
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
                          _transcribing ? pickLang(lang, en: 'Understanding…', ta: 'புரிந்துகொள்கிறேன்…', hi: 'समझ रहा हूँ…') : pickLang(lang, en: 'Listening… or type below', ta: 'கேட்கிறேன்… அல்லது கீழே தட்டச்சு செய்யவும்', hi: 'सुन रहा हूँ… या नीचे लिखें'),
                          style: const TextStyle(fontSize: 16),
                        ),
                      ),
                      FilledButton(
                        key: const Key('voice_done_button'),
                        onPressed: () async {
                          // Finish speaking now: the clip is still transcribed.
                          await SaarthiBridge.stopVoiceInput();
                        },
                        style: FilledButton.styleFrom(
                          backgroundColor: SaarthiColors.amberGlow,
                          foregroundColor: Colors.white,
                          minimumSize: const Size(72, 42),
                        ),
                        child: Text(
                          pickLang(lang, en: 'Done', ta: 'முடிந்தது', hi: 'हो गया'),
                          style: const TextStyle(fontSize: 15, fontWeight: FontWeight.w600),
                        ),
                      ),
                      IconButton(
                        icon: const Icon(Icons.close),
                        onPressed: () {
                          setState(() {
                            _listening = false;
                            _voiceMode = false;
                          });
                          SaarthiBridge.stopVoiceInput();
                        },
                      ),
                    ],
                  ),
                ),
              if (_isOffline)
                Container(
                  key: const Key('offline_banner'),
                  width: double.infinity,
                  margin: const EdgeInsets.symmetric(horizontal: 16, vertical: 6),
                  padding: const EdgeInsets.all(14),
                  decoration: BoxDecoration(
                    color: SaarthiColors.cardWarm,
                    borderRadius: BorderRadius.circular(18),
                    border: Border.all(color: SaarthiColors.terracotta),
                  ),
                  child: Row(
                    children: [
                      const Icon(Icons.wifi_off, color: SaarthiColors.terracotta, size: 28),
                      const SizedBox(width: 12),
                      Expanded(
                        child: Text(
                          pickLang(
                            lang,
                            en: 'I need internet for this. Please check your connection.',
                            ta: 'இதற்கு இணையம் தேவை. இணைப்பைச் சரிபார்க்கவும்.',
                            hi: 'इसके लिए इंटरनेट चाहिए। कृपया अपना कनेक्शन जाँचें।',
                          ),
                          style: const TextStyle(fontSize: 16, fontWeight: FontWeight.w600),
                        ),
                      ),
                    ],
                  ),
                ),
              Expanded(
                child: _isOffline
                    ? _OfflinePlansList(lang: lang, onSelect: _openOfflinePlan)
                    : _messages.isEmpty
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
                            onSelectChip: _sendMessage,
                            onCancelPlan: () {
                              setState(() {
                                _messages[index] = ChatMessage(
                                  isUser: false,
                                  text: pickLang(
                                    lang,
                                    en: 'Okay, cancelled. Ask me anything else.',
                                    ta: 'சரி, ரத்து செய்யப்பட்டது. வேறு எதுவும் கேளுங்கள்.',
                                    hi: 'ठीक है, रद्द कर दिया। कुछ और पूछें।',
                                  ),
                                );
                              });
                            },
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
                        onPressed: () {
                          if (_listening) {
                            // Tapping the mic again finishes the utterance.
                            SaarthiBridge.stopVoiceInput();
                          } else {
                            _startVoiceOrOffline();
                          }
                        },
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
    this.onSelectChip,
    this.onCancelPlan,
  });

  final ChatMessage msg;
  final AppLanguage lang;
  final ValueChanged<GuidancePlan> onStartGuidance;
  final ValueChanged<String>? onSelectChip;
  final VoidCallback? onCancelPlan;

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
            if (msg.plan == null && msg.chips.isNotEmpty && onSelectChip != null) ...[
              const SizedBox(height: 10),
              Wrap(
                spacing: 8,
                runSpacing: 8,
                children: msg.chips
                    .map(
                      (chip) => ActionChip(
                        label: Text(chip, style: const TextStyle(fontSize: 15)),
                        backgroundColor: SaarthiColors.peachSoft,
                        side: const BorderSide(color: SaarthiColors.peachBorder),
                        onPressed: () => onSelectChip!(chip),
                      ),
                    )
                    .toList(),
              ),
            ],
            if (msg.plan != null) ...[
              const Divider(height: 20),
              Text(
                pickLang(
                  lang,
                  en: "I'll show you each step:",
                  ta: 'ஒவ்வொரு படியையும் காட்டுகிறேன்:',
                  hi: 'मैं हर कदम दिखाऊँगा:',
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
                      Expanded(child: Text(naturalStepText(step.caption, lang), style: const TextStyle(fontSize: 16, height: 1.35))),
                    ],
                  ),
                );
              }),
              const SizedBox(height: 10),
              Row(
                children: [
                  Expanded(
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
                  if (onCancelPlan != null) ...[
                    const SizedBox(width: 8),
                    OutlinedButton(
                      onPressed: onCancelPlan,
                      child: Text(
                        pickLang(
                          lang,
                          en: 'Cancel',
                          ta: 'ரத்து',
                          hi: 'रद्द',
                        ),
                      ),
                    ),
                  ],
                ],
              ),
            ],
          ],
        ),
      ),
    );
  }
}

class _OfflinePlansList extends StatelessWidget {
  const _OfflinePlansList({
    required this.lang,
    required this.onSelect,
  });

  final AppLanguage lang;
  final ValueChanged<String> onSelect;

  @override
  Widget build(BuildContext context) {
    final cards = <({String title, String subtitle, String prompt, IconData icon})>[
      (
        title: pickLang(lang, en: 'Open Settings', ta: 'Settings திறக்கவும்', hi: 'Settings खोलें'),
        subtitle: pickLang(lang, en: 'Open phone Settings app', ta: 'போன் அமைப்புகளைத் திறக்க', hi: 'फ़ोन सेटिंग्स खोलें'),
        prompt: 'Open Settings',
        icon: Icons.settings_outlined,
      ),
      (
        title: pickLang(lang, en: 'Open WhatsApp', ta: 'WhatsApp திறக்கவும்', hi: 'WhatsApp खोलें'),
        subtitle: pickLang(lang, en: 'Open WhatsApp messages', ta: 'WhatsApp திறக்க', hi: 'WhatsApp खोलें'),
        prompt: 'Open WhatsApp',
        icon: Icons.chat_outlined,
      ),
      (
        title: pickLang(lang, en: 'Open YouTube', ta: 'YouTube திறக்கவும்', hi: 'YouTube खोलें'),
        subtitle: pickLang(lang, en: 'Open YouTube videos', ta: 'YouTube திறக்க', hi: 'YouTube खोलें'),
        prompt: 'Open YouTube',
        icon: Icons.play_circle_outline,
      ),
      (
        title: pickLang(lang, en: 'Open Chrome', ta: 'Chrome திறக்கவும்', hi: 'Chrome खोलें'),
        subtitle: pickLang(lang, en: 'Open web browser', ta: 'இணைய உலாவி திறக்க', hi: 'ब्राउज़र खोलें'),
        prompt: 'Open Chrome',
        icon: Icons.public_outlined,
      ),
      (
        title: pickLang(lang, en: 'Open Camera', ta: 'Camera திறக்கவும்', hi: 'Camera खोलें'),
        subtitle: pickLang(lang, en: 'Take a photo or video', ta: 'புகைப்படம் எடுக்க', hi: 'फोटो या वीडियो लें'),
        prompt: 'Open Camera',
        icon: Icons.camera_alt_outlined,
      ),
    ];

    return ListView(
      padding: const EdgeInsets.all(16),
      children: [
        Text(
          pickLang(
            lang,
            en: 'Offline quick guides (tap any card):',
            ta: 'ஆஃப்லைன் வழிகாட்டிகள் (அட்டையைத் தட்டவும்):',
            hi: 'ऑफ़लाइन गाइड (किसी भी कार्ड पर दबाएँ):',
          ),
          style: const TextStyle(fontSize: 18, fontWeight: FontWeight.w700),
        ),
        const SizedBox(height: 12),
        for (var i = 0; i < cards.length; i++)
          Padding(
            padding: const EdgeInsets.only(bottom: 12),
            child: Card(
              key: Key('offline_plan_card_$i'),
              color: SaarthiColors.cardWarm,
              elevation: 0,
              shape: RoundedRectangleBorder(
                borderRadius: BorderRadius.circular(18),
                side: const BorderSide(color: SaarthiColors.peachBorder),
              ),
              child: InkWell(
                borderRadius: BorderRadius.circular(18),
                onTap: () => onSelect(cards[i].prompt),
                child: Padding(
                  padding: const EdgeInsets.all(18),
                  child: Row(
                    children: [
                      CircleAvatar(
                        radius: 24,
                        backgroundColor: SaarthiColors.peachSoft,
                        child: Icon(cards[i].icon, color: SaarthiColors.terracotta, size: 28),
                      ),
                      const SizedBox(width: 16),
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text(
                              cards[i].title,
                              style: const TextStyle(fontSize: 18, fontWeight: FontWeight.w700),
                            ),
                            const SizedBox(height: 4),
                            Text(
                              cards[i].subtitle,
                              style: const TextStyle(fontSize: 14, color: SaarthiColors.inkMuted),
                            ),
                          ],
                        ),
                      ),
                      const Icon(Icons.arrow_forward_ios_rounded, color: SaarthiColors.terracotta),
                    ],
                  ),
                ),
              ),
            ),
          ),
      ],
    );
  }
}
