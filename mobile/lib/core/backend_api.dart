import 'dart:convert';
import 'package:flutter/foundation.dart';
import 'package:http/http.dart' as http;

import 'app_language.dart';

class GuidanceStepItem {
  const GuidanceStepItem({
    required this.caption,
    required this.speechText,
    required this.labels,
    this.stepId,
    this.viewIdHints = const [],
    this.roles = const [],
    this.regionHint,
    this.expectedPackage,
  });

  final String caption;
  final String speechText;
  final List<String> labels;
  final String? stepId;
  final List<String> viewIdHints;
  final List<String> roles;
  final String? regionHint;
  final String? expectedPackage;

  Map<String, dynamic> toMap() => {
        'stepId': stepId,
        'caption': caption,
        'speechText': speechText,
        'labels': labels,
        'viewIdHints': viewIdHints,
        'roles': roles,
        'regionHint': regionHint,
        'expectedPackage': expectedPackage,
      };
}

class GuidancePlan {
  const GuidancePlan({
    required this.replyText,
    required this.appPackage,
    required this.steps,
    this.completionText = '',
    this.launchTargetOnStart = false,
  });

  final String replyText;
  final String? appPackage;
  final List<GuidanceStepItem> steps;
  final String completionText;
  final bool launchTargetOnStart;
}

/// Connects chat utterances to the local Docker / cloud FastAPI backend,
/// with an offline curated fallback if the server is unreachable.
class SaarthiBackendApi {
  static const String _envBaseUrl = String.fromEnvironment('SAARTHI_BACKEND_URL');

  static List<String> baseCandidatesFor({
    bool releaseMode = kReleaseMode,
    String envUrl = _envBaseUrl,
  }) {
    final trimmed = envUrl.trim();
    if (trimmed.isNotEmpty) {
      return [trimmed];
    }
    if (releaseMode) {
      return const [];
    }
    return const [
      'http://10.0.2.2:8000',
      'http://localhost:8000',
    ];
  }

  static List<String> get _baseCandidates => baseCandidatesFor();

  String? _activeBase;
  String? _deviceJwt;
  String? _sessionId;
  int _eventSeq = 0;

  String? get activeBase => _activeBase;
  String? get deviceJwt => _deviceJwt;
  String? get sessionId => _sessionId;
  int get eventSeq => _eventSeq;

  Future<GuidancePlan> sendUtterance(String message, AppLanguage lang) async {
    try {
      await _ensureSession();
      if (_activeBase != null && _deviceJwt != null && _sessionId != null) {
        _eventSeq++;
        final resp = await http
            .post(
              Uri.parse('$_activeBase/v1/sessions/$_sessionId/events'),
              headers: {
                'Content-Type': 'application/json',
                'Authorization': 'Bearer $_deviceJwt',
              },
              body: jsonEncode({
                'event_seq': _eventSeq,
                'type': 'UTTERANCE',
                'utterance': {'text': message},
              }),
            )
            .timeout(const Duration(seconds: 5));

        if (resp.statusCode == 200) {
          final data = jsonDecode(resp.body) as Map<String, dynamic>;
          final directive = (data['directive'] as Map<String, dynamic>?) ?? {};
          final reply = (directive['caption_text'] as String?) ??
              (directive['speech_text'] as String?) ??
              _fallbackPlan(message, lang).replyText;

          final planMap = data['plan'] as Map<String, dynamic>?;
          if (planMap != null && planMap['steps'] is List) {
            final rawSteps = planMap['steps'] as List<dynamic>;
            if (rawSteps.length >= 3) {
              final steps = rawSteps.map((s) {
                final step = s as Map<String, dynamic>;
                final spec = (step['target_spec'] as Map<String, dynamic>?) ?? {};
                final expectedAfter = (step['expected_after'] as Map<String, dynamic>?) ?? {};
                final caption = (step['caption_text'] as String?) ?? 'Tap here';
                final speech = (step['speech_text'] as String?) ?? caption;
                return GuidanceStepItem(
                  stepId: step['step_id'] as String?,
                  caption: caption,
                  speechText: speech,
                  labels: ((spec['labels'] as List<dynamic>?) ?? const [])
                      .map((e) => e.toString())
                      .toList(),
                  viewIdHints: ((spec['view_id_hints'] as List<dynamic>?) ?? const [])
                      .map((e) => e.toString())
                      .toList(),
                  roles: ((spec['roles'] as List<dynamic>?) ?? const [])
                      .map((e) => e.toString())
                      .toList(),
                  regionHint: spec['region_hint'] as String?,
                  expectedPackage: (step['instruction_key'] == 'open_app' ||
                          step['instruction_key'] == 'ensure_whatsapp_open')
                      ? (expectedAfter['package'] as String? ?? 'com.whatsapp')
                      : null,
                );
              }).toList();
              return GuidancePlan(
                replyText: reply,
                appPackage: planMap['app_package'] as String?,
                steps: steps,
                completionText: pickLang(
                  lang,
                  en: 'Done! Task completed.',
                  ta: 'முடிந்தது! பணி நிறைவடைந்தது.',
                  hi: 'हो गया! कार्य पूरा हुआ।',
                ),
                launchTargetOnStart: false,
              );
            }
          }
        }
      }
    } catch (_) {
      // Fall back to curated offline plan
    }
    return _fallbackPlan(message, lang);
  }

  Future<void> _ensureSession() async {
    if (_sessionId != null && _deviceJwt != null) return;
    for (final base in _baseCandidates) {
      try {
        final reg = await http
            .post(
              Uri.parse('$base/v1/devices/register'),
              headers: {'Content-Type': 'application/json'},
              body: jsonEncode({'app_version': '0.1.0', 'platform': 'android'}),
            )
            .timeout(const Duration(seconds: 2));
        if (reg.statusCode == 201) {
          _activeBase = base;
          _deviceJwt = (jsonDecode(reg.body) as Map<String, dynamic>)['device_token'] as String?;
          final sess = await http
              .post(
                Uri.parse('$base/v1/sessions'),
                headers: {
                  'Content-Type': 'application/json',
                  'Authorization': 'Bearer $_deviceJwt',
                },
                body: jsonEncode({'entry_point': 'chat_msg'}),
              )
              .timeout(const Duration(seconds: 2));
          if (sess.statusCode == 201) {
            _sessionId = (jsonDecode(sess.body) as Map<String, dynamic>)['session_id'] as String?;
          }
          return;
        }
      } catch (_) {}
    }
  }

  GuidancePlan _fallbackPlan(String message, AppLanguage lang) {
    final lower = message.toLowerCase();
    if (lower.contains('whatsapp') || lower.contains('font') || lower.contains('text')) {
      final s1 = pickLang(lang, en: 'Tap on WhatsApp to open it', ta: 'WhatsApp-ஐ தட்டவும்', hi: 'WhatsApp खोलने के लिए दबाएँ');
      final s2 = pickLang(lang, en: 'Tap the three dots at the top right', ta: 'மேல் வலதுபுறம் உள்ள மூன்று புள்ளிகளைத் தட்டவும்', hi: 'ऊपर दाईं ओर तीन बिंदुओं पर दबाएँ');
      final s3 = pickLang(lang, en: 'Tap on Settings', ta: 'Settings-ஐத் தட்டவும்', hi: 'Settings पर दबाएँ');
      final s4 = pickLang(lang, en: 'Tap on Chats', ta: 'Chats-ஐத் தட்டவும்', hi: 'Chats पर दबाएँ');
      final s5 = pickLang(lang, en: 'Tap on Font size', ta: 'Font size-ஐத் தட்டவும்', hi: 'Font size पर दबाएँ');
      final s6 = pickLang(lang, en: 'Select Large to increase font size', ta: 'Large-ஐத் தேர்ந்தெடுக்கவும்', hi: 'फ़ॉन्ट बड़ा करने के लिए Large चुनें');
      return GuidancePlan(
        replyText: pickLang(
          lang,
          en: "Sure! I'll help you increase the font size in WhatsApp.",
          ta: 'சரி! WhatsApp-ல் எழுத்து அளவை பெரிதாக்க உதவுகிறேன்.',
          hi: 'ज़रूर! मैं WhatsApp में फ़ॉन्ट बड़ा करने में मदद करूँगा।',
        ),
        appPackage: 'com.whatsapp',
        launchTargetOnStart: false,
        completionText: pickLang(
          lang,
          en: 'Done! Your font is now Large',
          ta: 'முடிந்தது! எழுத்து அளவு இப்போது பெரியதாகிவிட்டது',
          hi: 'हो गया! आपका फ़ॉन्ट अब बड़ा है',
        ),
        steps: [
          GuidanceStepItem(
            caption: s1,
            speechText: s1,
            labels: const ['WhatsApp'],
            roles: const ['text', 'button', 'image_button', 'other'],
            expectedPackage: 'com.whatsapp',
          ),
          GuidanceStepItem(
            caption: s2,
            speechText: s2,
            labels: const ['More options', 'Menu', 'More', 'Overflow', 'மேலும் விருப்பங்கள்', 'अधिक विकल्प'],
            viewIdHints: const ['menuitem_overflow', 'overflow', 'more_options', 'menu'],
            roles: const ['image_button', 'button', 'image'],
            regionHint: 'top_right',
          ),
          GuidanceStepItem(
            caption: s3,
            speechText: s3,
            labels: const ['Settings', 'அமைப்புகள்', 'सेटिंग्स'],
            viewIdHints: const ['settings', 'title'],
            roles: const ['text', 'button', 'other'],
          ),
          GuidanceStepItem(
            caption: s4,
            speechText: s4,
            labels: const ['Chats', 'அரட்டைகள்', 'चैट'],
            viewIdHints: const ['chats_settings', 'title'],
            roles: const ['text', 'other'],
          ),
          GuidanceStepItem(
            caption: s5,
            speechText: s5,
            labels: const ['Font size', 'எழுத்து அளவு', 'फ़ॉन्ट का आकार'],
            viewIdHints: const ['font_size', 'pref_font_size', 'title'],
            roles: const ['text', 'other'],
          ),
          GuidanceStepItem(
            caption: s6,
            speechText: s6,
            labels: const ['Large', 'பெரியது', 'बड़ा'],
            viewIdHints: const ['font_large'],
            roles: const ['radio', 'text', 'button'],
          ),
        ],
      );
    }
    if (lower.contains('wi-fi') || lower.contains('wifi') || lower.contains('internet')) {
      final s1 = pickLang(lang, en: 'Tap on Network & internet', ta: 'Network & internet-ஐத் தட்டவும்', hi: 'Network & internet पर दबाएँ');
      final s2 = pickLang(lang, en: 'Tap on Internet', ta: 'Internet-ஐத் தட்டவும்', hi: 'Internet पर दबाएँ');
      final s3 = pickLang(lang, en: 'Turn on the Wi-Fi switch', ta: 'Wi-Fi சுவிட்சை இயக்கவும்', hi: 'वाई-फ़ाई स्विच चालू करें');
      return GuidancePlan(
        replyText: pickLang(
          lang,
          en: "Sure! I'll guide you to turn on Wi-Fi in Settings.",
          ta: 'சரி! Settings-ல் Wi-Fi இயக்க வழிகாட்டுகிறேன்.',
          hi: 'ज़रूर! सेटिंग्स में वाई-फ़ाई चालू करने में मदद करूँगा।',
        ),
        appPackage: 'com.android.settings',
        launchTargetOnStart: true,
        completionText: pickLang(lang, en: 'Done! Wi-Fi settings ready', ta: 'முடிந்தது! Wi-Fi அமைப்பு தயார்', hi: 'हो गया! वाई-फ़ाई सेटिंग तैयार है'),
        steps: [
          GuidanceStepItem(caption: s1, speechText: s1, labels: const ['Network & internet', 'Connections', 'Wi-Fi']),
          GuidanceStepItem(caption: s2, speechText: s2, labels: const ['Internet', 'Wi-Fi']),
          GuidanceStepItem(caption: s3, speechText: s3, labels: const ['Wi-Fi', 'Use Wi-Fi'], roles: const ['switch', 'text']),
        ],
      );
    }
    final d1 = pickLang(lang, en: 'Tap on Display', ta: 'Display-ஐத் தட்டவும்', hi: 'Display पर दबाएँ');
    final d2 = pickLang(lang, en: 'Tap on Display size and text', ta: 'Display size and text-ஐத் தட்டவும்', hi: 'Display size and text पर दबाएँ');
    final d3 = pickLang(lang, en: 'Tap on Font size', ta: 'Font size-ஐத் தட்டவும்', hi: 'Font size पर दबाएँ');
    return GuidancePlan(
      replyText: pickLang(
        lang,
        en: "Sure! Here's how to make phone text bigger in Settings.",
        ta: 'சரி! Phone Settings-ல் எழுத்து அளவை பெரிதாக்கலாம்.',
        hi: 'ज़रूर! फ़ोन सेटिंग्स में टेक्स्ट बड़ा करने में मदद करूँगा।',
      ),
      appPackage: 'com.android.settings',
      launchTargetOnStart: true,
      completionText: pickLang(lang, en: 'Done! Text size updated', ta: 'முடிந்தது! எழுத்து அளவு மாற்றப்பட்டது', hi: 'हो गया! टेक्स्ट का आकार बदल गया'),
      steps: [
        GuidanceStepItem(caption: d1, speechText: d1, labels: const ['Display', 'Display & touch']),
        GuidanceStepItem(caption: d2, speechText: d2, labels: const ['Display size and text', 'Font size', 'Font size and style']),
        GuidanceStepItem(caption: d3, speechText: d3, labels: const ['Font size']),
      ],
    );
  }
}
