import 'dart:async';
import 'dart:convert';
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
    this.expectedAfter,
  });

  final String caption;
  final String speechText;
  final List<String> labels;
  final String? stepId;
  final List<String> viewIdHints;
  final List<String> roles;
  final String? regionHint;
  final String? expectedPackage;
  final Map<String, dynamic>? expectedAfter;

  Map<String, dynamic> toMap() => {
        'stepId': stepId,
        'caption': caption,
        'speechText': speechText,
        'labels': labels,
        'viewIdHints': viewIdHints,
        'roles': roles,
        'regionHint': regionHint,
        'expectedPackage': expectedPackage,
        if (expectedAfter != null) 'expectedAfter': expectedAfter,
      };
}

class GuidancePlan {
  const GuidancePlan({
    required this.replyText,
    required this.appPackage,
    required this.steps,
    this.completionText = '',
    this.launchTargetOnStart = false,
    this.isGroundedPlan = false,
  });

  final String replyText;
  final String? appPackage;
  final List<GuidanceStepItem> steps;
  final String completionText;
  final bool launchTargetOnStart;
  final bool isGroundedPlan;
}

/// Connects chat utterances to the local Docker / cloud FastAPI backend,
/// with an offline curated fallback if the server is unreachable.
class SaarthiBackendApi {
  SaarthiBackendApi({http.Client? client}) : _client = client ?? http.Client();

  /// Shared instance so Home/Chat share prewarmed session and unreachable cache.
  static final SaarthiBackendApi shared = SaarthiBackendApi();

  static const List<String> _baseCandidates = [
    'http://10.0.2.2:8000',
    'http://localhost:8000',
  ];
  static const Duration _probeTimeout = Duration(milliseconds: 350);
  static const Duration _utteranceTimeout = Duration(milliseconds: 1500);
  static const Duration _unreachableCooldown = Duration(seconds: 15);

  final http.Client _client;
  String? _activeBase;
  String? _deviceJwt;
  String? _sessionId;
  AppLanguage? _sessionLang;
  int _eventSeq = 0;
  bool _consentTrace = false;
  bool _visualFallback = false;
  DateTime? _unreachableUntil;
  Future<void>? _ensureSessionInFlight;

  bool get isInUnreachableCooldown =>
      _unreachableUntil != null && DateTime.now().isBefore(_unreachableUntil!);

  Future<void> prewarmSession(AppLanguage lang) async {
    try {
      await _ensureSession(lang);
    } catch (_) {
      // Best-effort warmup; offline fallback handles unreachable backends.
    }
  }

  /// Returns curated multi-step plans synchronously (0 ms) without waiting on network.
  GuidancePlan? instantLocalPlanFor(String message, AppLanguage lang) {
    final lower = message.toLowerCase();
    final hasFontIntent = lower.contains('font') ||
        lower.contains('text size') ||
        lower.contains('text bigger') ||
        lower.contains('larger text') ||
        lower.contains('bigger text') ||
        message.contains('फ़ॉन्ट') ||
        message.contains('எழுத்து');
    final isCurated = lower.contains('notification') ||
        lower.contains('mute') ||
        lower.contains('notify') ||
        message.contains('अधिसूचना') ||
        message.contains('नोटिफिकेशन') ||
        message.contains('அறிவிப்பு') ||
        lower.contains('wallpaper') ||
        lower.contains('background') ||
        lower.contains('theme') ||
        message.contains('वॉलपेपर') ||
        message.contains('வால்பேப்பர்') ||
        lower.contains('wi-fi') ||
        lower.contains('wifi') ||
        lower.contains('internet') ||
        hasFontIntent;
    if (!isCurated) return null;
    return _fallbackPlan(message, lang);
  }

  void resetConnectionCache() {
    _unreachableUntil = null;
    _activeBase = null;
    _deviceJwt = null;
    _sessionId = null;
    _sessionLang = null;
    _ensureSessionInFlight = null;
  }

  Future<bool> updateConsentPreferences({
    required AppLanguage lang,
    required bool consentTrace,
    required bool visualFallback,
  }) async {
    _consentTrace = consentTrace;
    _visualFallback = visualFallback;
    await _ensureSession(lang);
    if (_activeBase == null || _deviceJwt == null) return false;
    try {
      final script = switch (lang) {
        AppLanguage.en => 'english',
        AppLanguage.ta => 'tamil',
        AppLanguage.hi => 'latin',
      };
      final resp = await _client
          .put(
            Uri.parse('$_activeBase/v1/preferences'),
            headers: {
              'Content-Type': 'application/json',
              'Authorization': 'Bearer $_deviceJwt',
            },
            body: jsonEncode({
              'language': lang.code,
              'caption_script': script,
              'speech_rate': 0.85,
              'guidance_mode': 'step_by_step',
              'echo_enabled': true,
              'visual_fallback': _visualFallback,
              'share_contact_names': false,
              'consent_trace': _consentTrace,
            }),
          )
          .timeout(_probeTimeout);
      return resp.statusCode == 200;
    } catch (_) {
      return false;
    }
  }

  String? get activeBase => _activeBase;
  String? get deviceJwt => _deviceJwt;
  String? get sessionId => _sessionId;
  int get eventSeq => _eventSeq;

  GuidancePlan offlinePlanFor(String message, AppLanguage lang) =>
      _fallbackPlan(message, lang);

  Future<GuidancePlan> sendUtterance(String message, AppLanguage lang) async {
    try {
      await _ensureSession(lang);
      if (_activeBase != null && _deviceJwt != null && _sessionId != null) {
        _eventSeq++;
        final resp = await _client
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
            .timeout(_utteranceTimeout);

        if (resp.statusCode == 200) {
          final data = jsonDecode(resp.body) as Map<String, dynamic>;
          final parsed = parseEventResponse(data, message, lang);
          if (parsed != null) return parsed;
        }
      }
    } catch (_) {
      // Fall back to curated offline plan and avoid stalling follow-up messages
      _sessionId = null;
      _unreachableUntil = DateTime.now().add(_unreachableCooldown);
    }
    return _fallbackPlan(message, lang);
  }

  static const Map<String, String> _knownAppPackages = {
    'whatsapp': 'com.whatsapp',
    'youtube': 'com.google.android.youtube',
    'chrome': 'com.android.chrome',
    'browser': 'com.android.chrome',
    'gmail': 'com.google.android.gm',
    'email': 'com.google.android.gm',
    'mail': 'com.google.android.gm',
    'maps': 'com.google.android.apps.maps',
    'navigation': 'com.google.android.apps.maps',
    'directions': 'com.google.android.apps.maps',
    'camera': 'com.android.camera2',
    'photos': 'com.google.android.apps.photos',
    'gallery': 'com.google.android.apps.photos',
    'phone': 'com.google.android.dialer',
    'dialer': 'com.google.android.dialer',
    'messages': 'com.google.android.apps.messaging',
    'sms': 'com.google.android.apps.messaging',
    'clock': 'com.google.android.deskclock',
    'alarm': 'com.google.android.deskclock',
    'timer': 'com.google.android.deskclock',
    'calendar': 'com.google.android.calendar',
    'play store': 'com.android.vending',
    'playstore': 'com.android.vending',
    'settings': 'com.android.settings',
  };

  static String? inferAppPackage(String query) {
    final lower = query.toLowerCase();
    for (final entry in _knownAppPackages.entries) {
      final keyword = entry.key;
      final pattern = RegExp('(^|[^a-z0-9])${RegExp.escape(keyword)}([^a-z0-9]|\$)');
      if (pattern.hasMatch(lower)) {
        return entry.value;
      }
    }
    if (lower.contains('wa ')) return 'com.whatsapp';
    return null;
  }

  static String _displayNameForPackage(String packageName) {
    switch (packageName) {
      case 'com.whatsapp':
      case 'com.whatsapp.w4b':
        return 'WhatsApp';
      case 'com.google.android.youtube':
        return 'YouTube';
      case 'com.android.chrome':
        return 'Chrome';
      case 'com.google.android.gm':
        return 'Gmail';
      case 'com.google.android.apps.maps':
        return 'Maps';
      case 'com.android.camera2':
        return 'Camera';
      case 'com.google.android.apps.photos':
        return 'Photos';
      case 'com.google.android.dialer':
        return 'Phone';
      case 'com.google.android.apps.messaging':
        return 'Messages';
      case 'com.google.android.deskclock':
        return 'Clock';
      case 'com.google.android.calendar':
        return 'Calendar';
      case 'com.android.vending':
        return 'Play Store';
      case 'com.android.settings':
        return 'Settings';
      default:
        return packageName.split('.').last;
    }
  }

  GuidancePlan? parseEventResponse(
    Map<String, dynamic> data,
    String message,
    AppLanguage lang,
  ) {
    final directive = (data['directive'] as Map<String, dynamic>?) ?? {};
    final reply = (directive['caption_text'] as String?) ??
        (directive['speech_text'] as String?) ??
        _fallbackPlan(message, lang).replyText;

    final planMap = data['plan'] as Map<String, dynamic>?;
    if (planMap != null && planMap['steps'] is List) {
      final rawSteps = planMap['steps'] as List<dynamic>;
      if (rawSteps.isNotEmpty) {
        final steps = rawSteps.map((s) {
          final step = s as Map<String, dynamic>;
          final spec = (step['target_spec'] as Map<String, dynamic>?) ?? {};
          final expectedAfter =
              (step['expected_after'] as Map<String, dynamic>?) ?? {};
          final assist = step['assist'] as Map<String, dynamic>?;
          final key = step['instruction_key']?.toString() ?? '';
          final isOpenApp = assist?['type'] == 'OPEN_APP' ||
              key == 'open_app' ||
              key == 'ensure_whatsapp_open' ||
              key.startsWith('open_');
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
            expectedPackage: isOpenApp
                ? (assist?['package'] as String? ??
                    expectedAfter['package'] as String? ??
                    planMap['app_package'] as String? ??
                    data['app_package'] as String?)
                : null,
            expectedAfter: expectedAfter.isNotEmpty ? expectedAfter : null,
          );
        }).toList();
        final appPkg = (planMap['app_package'] as String?) ??
            (data['app_package'] as String?) ??
            inferAppPackage(message);
        return GuidancePlan(
          replyText: reply,
          appPackage: appPkg,
          steps: steps,
          completionText: pickLang(
            lang,
            en: 'Done! Task completed.',
            ta: 'முடிந்தது! பணி நிறைவடைந்தது.',
            hi: 'हो गया! कार्य पूरा हुआ।',
          ),
          launchTargetOnStart: appPkg != null,
        );
      }
    }

    final rawHighLevel = data['high_level_plan'];
    if (rawHighLevel is List && rawHighLevel.isNotEmpty) {
      final firstText = rawHighLevel.first.toString();
      final appPkg = (data['app_package'] as String?) ??
          inferAppPackage(message) ??
          inferAppPackage(firstText);
      final appDisplayLower =
          appPkg != null ? _displayNameForPackage(appPkg).toLowerCase() : null;
      final steps = rawHighLevel.asMap().entries.map((entry) {
        final stepText = entry.value.toString().trim();
        final stepLower = stepText.toLowerCase();
        final mentionsApp =
            appDisplayLower != null && stepLower.contains(appDisplayLower);
        final isFirstOpen = entry.key == 0 &&
            (stepLower.startsWith('open ') ||
                stepLower.contains('launch ') ||
                (mentionsApp &&
                    (stepLower.contains('open') ||
                        stepLower.contains('tap') ||
                        stepText.contains('திற') ||
                        stepText.contains('खोल'))));
        return GuidanceStepItem(
          caption: stepText,
          speechText: stepText,
          labels: [stepText],
          expectedPackage: isFirstOpen ? appPkg : null,
          expectedAfter: isFirstOpen && appPkg != null ? {'package': appPkg} : null,
        );
      }).toList();
      return GuidancePlan(
        replyText: reply,
        appPackage: appPkg,
        steps: steps,
        completionText: pickLang(
          lang,
          en: 'Done! Task completed.',
          ta: 'முடிந்தது! பணி நிறைவடைந்தது.',
          hi: 'हो गया! कार्य पूरा हुआ।',
        ),
        launchTargetOnStart: appPkg != null,
        isGroundedPlan: true,
      );
    }

    final inferredPkg = (data['app_package'] as String?) ?? inferAppPackage(message);
    if (inferredPkg != null) {
      final appName = _displayNameForPackage(inferredPkg);
      final openStep = pickLang(
        lang,
        en: 'Open $appName',
        ta: '$appName-ஐத் திறக்கவும்',
        hi: '$appName खोलें',
      );
      return GuidancePlan(
        replyText: reply,
        appPackage: inferredPkg,
        steps: [
          GuidanceStepItem(
            caption: openStep,
            speechText: openStep,
            labels: [appName],
            expectedPackage: inferredPkg,
          ),
        ],
        completionText: pickLang(
          lang,
          en: 'Done! Opened $appName.',
          ta: 'முடிந்தது! $appName திறக்கப்பட்டது.',
          hi: 'हो गया! $appName खुल गया।',
        ),
        launchTargetOnStart: true,
      );
    }
    return null;
  }

  Future<void> _ensureSession(AppLanguage lang) {
    final inflight = _ensureSessionInFlight;
    if (inflight != null) return inflight;
    final future = _ensureSessionImpl(lang).whenComplete(() {
      _ensureSessionInFlight = null;
    });
    _ensureSessionInFlight = future;
    return future;
  }

  Future<void> _ensureSessionImpl(AppLanguage lang) async {
    if (_sessionId != null && _deviceJwt != null) {
      if (_sessionLang != lang && _activeBase != null) {
        try {
          final script = switch (lang) {
            AppLanguage.en => 'english',
            AppLanguage.ta => 'tamil',
            AppLanguage.hi => 'latin',
          };
          await _client
              .put(
                Uri.parse('$_activeBase/v1/preferences'),
                headers: {
                  'Content-Type': 'application/json',
                  'Authorization': 'Bearer $_deviceJwt',
                },
                body: jsonEncode({
                  'language': lang.code,
                  'caption_script': script,
                  'speech_rate': 0.85,
                  'guidance_mode': 'step_by_step',
                  'echo_enabled': true,
                  'visual_fallback': _visualFallback,
                  'share_contact_names': false,
                  'consent_trace': _consentTrace,
                }),
              )
              .timeout(_probeTimeout);
          _sessionLang = lang;
        } catch (_) {}
      }
      return;
    }

    if (isInUnreachableCooldown) {
      return;
    }

    final winner = await _probeFirstReachableBase(lang);
    if (winner == null) {
      _unreachableUntil = DateTime.now().add(_unreachableCooldown);
      return;
    }

    _unreachableUntil = null;
    _activeBase = winner.base;
    _deviceJwt = winner.deviceToken;
    try {
      final sess = await _client
          .post(
            Uri.parse('${winner.base}/v1/sessions'),
            headers: {
              'Content-Type': 'application/json',
              'Authorization': 'Bearer $_deviceJwt',
            },
            body: jsonEncode({
              'entry_point': 'chat_msg',
              'ui_locale': lang.code,
            }),
          )
          .timeout(_probeTimeout);
      if (sess.statusCode == 201) {
        _sessionId = (jsonDecode(sess.body)
            as Map<String, dynamic>)['session_id'] as String?;
        _sessionLang = lang;
      } else {
        _unreachableUntil = DateTime.now().add(_unreachableCooldown);
      }
    } catch (_) {
      _unreachableUntil = DateTime.now().add(_unreachableCooldown);
    }
  }

  Future<({String base, String deviceToken})?> _probeFirstReachableBase(
    AppLanguage lang,
  ) {
    final completer = Completer<({String base, String deviceToken})?>();
    var remaining = _baseCandidates.length;

    for (final base in _baseCandidates) {
      () async {
        try {
          final reg = await _client
              .post(
                Uri.parse('$base/v1/devices/register'),
                headers: {'Content-Type': 'application/json'},
                body: jsonEncode({
                  'app_version': '0.1.0',
                  'platform': 'android',
                  'locale': lang.code,
                }),
              )
              .timeout(_probeTimeout);
          if (reg.statusCode == 201) {
            final token = (jsonDecode(reg.body)
                as Map<String, dynamic>)['device_token'] as String?;
            if (token != null && !completer.isCompleted) {
              completer.complete((base: base, deviceToken: token));
            }
          }
        } catch (_) {
          // Ignore individual candidate failure; fail only if all candidates fail.
        } finally {
          remaining--;
          if (remaining == 0 && !completer.isCompleted) {
            completer.complete(null);
          }
        }
      }();
    }

    return completer.future;
  }

  GuidancePlan _fallbackPlan(String message, AppLanguage lang) {
    final lower = message.toLowerCase();
    if (lower.contains('notification') ||
        lower.contains('mute') ||
        lower.contains('notify') ||
        message.contains('अधिसूचना') ||
        message.contains('नोटिफिकेशन') ||
        message.contains('அறிவிப்பு')) {
      final n1 = pickLang(lang,
          en: 'Tap on WhatsApp to open it',
          ta: 'WhatsApp-ஐத் தட்டவும்',
          hi: 'WhatsApp खोलने के लिए दबाएँ');
      final n2 = pickLang(lang,
          en: 'Tap the three dots at the top right',
          ta: 'மேல் வலதுபுறம் உள்ள மூன்று புள்ளிகளைத் தட்டவும்',
          hi: 'ऊपर दाईं ओर तीन बिंदुओं पर दबाएँ');
      final n3 = pickLang(lang,
          en: 'Tap on Settings',
          ta: 'Settings-ஐத் தட்டவும்',
          hi: 'Settings पर दबाएँ');
      final n4 = pickLang(lang,
          en: 'Tap on Notifications',
          ta: 'Notifications-ஐத் தட்டவும்',
          hi: 'Notifications पर दबाएँ');
      final n5 = pickLang(lang,
          en: 'Tap Conversation tones to toggle sounds',
          ta: 'Conversation tones-ஐத் தட்டி ஒலியை மாற்றவும்',
          hi: 'आवाज़ बदलने के लिए Conversation tones दबाएँ');
      return GuidancePlan(
        replyText: pickLang(
          lang,
          en: "Sure! I'll guide you to manage WhatsApp notifications.",
          ta: 'சரி! WhatsApp அறிவிப்புகளை மாற்ற உதவுகிறேன்.',
          hi: 'ज़रूर! WhatsApp नोटिफिकेशन बदलने में मदद करूँगा।',
        ),
        appPackage: 'com.whatsapp',
        launchTargetOnStart: true,
        completionText: pickLang(
          lang,
          en: 'Done! Notification settings opened',
          ta: 'முடிந்தது! அறிவிப்பு அமைப்பு தயார்',
          hi: 'हो गया! नोटिफिकेशन सेटिंग खुल गई',
        ),
        steps: [
          GuidanceStepItem(
            caption: n1,
            speechText: n1,
            labels: const ['WhatsApp'],
            roles: const ['text', 'button', 'image_button', 'other'],
            expectedPackage: 'com.whatsapp',
            expectedAfter: const {'package': 'com.whatsapp'},
          ),
          GuidanceStepItem(
            caption: n2,
            speechText: n2,
            labels: const [
              'More options',
              'Menu',
              'More',
              'Overflow',
              'மேலும் விருப்பங்கள்',
              'अधिक विकल्प'
            ],
            viewIdHints: const [
              'menuitem_overflow',
              'overflow',
              'more_options',
              'menu'
            ],
            roles: const ['image_button', 'button', 'image'],
            regionHint: 'top_right',
            expectedAfter: const {
              'any_of_labels': ['Settings', 'Linked devices', 'New group', 'அமைப்புகள்'],
              'package': 'com.whatsapp',
            },
          ),
          GuidanceStepItem(
            caption: n3,
            speechText: n3,
            labels: const ['Settings', 'அமைப்புகள்', 'सेटिंग्स'],
            viewIdHints: const ['settings', 'title'],
            roles: const ['text', 'button', 'other'],
            expectedAfter: const {
              'any_of_labels': ['Account', 'Privacy', 'Notifications', 'அறிவிப்புகள்'],
              'package': 'com.whatsapp',
            },
          ),
          GuidanceStepItem(
            caption: n4,
            speechText: n4,
            labels: const ['Notifications', 'அறிவிப்புகள்', 'नोटिफिकेशन'],
            viewIdHints: const ['notifications', 'title'],
            roles: const ['text', 'link_or_row', 'other'],
            expectedAfter: const {
              'any_of_labels': ['Conversation tones', 'Notification tone', 'Vibrate'],
              'package': 'com.whatsapp',
            },
          ),
          GuidanceStepItem(
            caption: n5,
            speechText: n5,
            labels: const [
              'Conversation tones',
              'Notification tone',
              'Mute notifications'
            ],
            viewIdHints: const [
              'conversation_sound_switch',
              'switchWidget',
              'title'
            ],
            roles: const ['switch', 'text', 'other'],
          ),
        ],
      );
    }
    if (lower.contains('wallpaper') ||
        lower.contains('background') ||
        lower.contains('theme') ||
        message.contains('वॉलपेपर') ||
        message.contains('வால்பேப்பர்')) {
      final w1 = pickLang(lang,
          en: 'Tap on WhatsApp to open it',
          ta: 'WhatsApp-ஐத் தட்டவும்',
          hi: 'WhatsApp खोलने के लिए दबाएँ');
      final w2 = pickLang(lang,
          en: 'Tap the three dots at the top right',
          ta: 'மேல் வலதுபுறம் உள்ள மூன்று புள்ளிகளைத் தட்டவும்',
          hi: 'ऊपर दाईं ओर तीन बिंदुओं पर दबाएँ');
      final w3 = pickLang(lang,
          en: 'Tap on Settings',
          ta: 'Settings-ஐத் தட்டவும்',
          hi: 'Settings पर दबाएँ');
      final w4 = pickLang(lang,
          en: 'Tap on Chats', ta: 'Chats-ஐத் தட்டவும்', hi: 'Chats पर दबाएँ');
      final w5 = pickLang(lang,
          en: 'Tap on Wallpaper',
          ta: 'Wallpaper-ஐத் தட்டவும்',
          hi: 'Wallpaper पर दबाएँ');
      final w6 = pickLang(lang,
          en: 'Choose Bright, Dark, or Solid Colors',
          ta: 'Bright, Dark அல்லது Solid Colors தேர்ந்தெடுக்கவும்',
          hi: 'Bright, Dark या Solid Colors चुनें');
      return GuidancePlan(
        replyText: pickLang(
          lang,
          en: "Sure! I'll help you change your WhatsApp chat wallpaper.",
          ta: 'சரி! WhatsApp வால்பேப்பரை மாற்ற உதவுகிறேன்.',
          hi: 'ज़रूर! WhatsApp वॉलपेपर बदलने में मदद करूँगा।',
        ),
        appPackage: 'com.whatsapp',
        launchTargetOnStart: true,
        completionText: pickLang(
          lang,
          en: 'Done! Choose your preferred wallpaper',
          ta: 'முடிந்தது! உங்கள் வால்பேப்பரைத் தேர்ந்தெடுக்கவும்',
          hi: 'हो गया! अपना पसंदीदा वॉलपेपर चुनें',
        ),
        steps: [
          GuidanceStepItem(
            caption: w1,
            speechText: w1,
            labels: const ['WhatsApp'],
            roles: const ['text', 'button', 'image_button', 'other'],
            expectedPackage: 'com.whatsapp',
            expectedAfter: const {'package': 'com.whatsapp'},
          ),
          GuidanceStepItem(
            caption: w2,
            speechText: w2,
            labels: const [
              'More options',
              'Menu',
              'More',
              'Overflow',
              'மேலும் விருப்பங்கள்',
              'अधिक विकल्प'
            ],
            viewIdHints: const [
              'menuitem_overflow',
              'overflow',
              'more_options',
              'menu'
            ],
            roles: const ['image_button', 'button', 'image'],
            regionHint: 'top_right',
            expectedAfter: const {
              'any_of_labels': ['Settings', 'Linked devices', 'New group', 'அமைப்புகள்'],
              'package': 'com.whatsapp',
            },
          ),
          GuidanceStepItem(
            caption: w3,
            speechText: w3,
            labels: const ['Settings', 'அமைப்புகள்', 'सेटिंग्स'],
            viewIdHints: const ['settings', 'title'],
            roles: const ['text', 'button', 'other'],
            expectedAfter: const {
              'any_of_labels': ['Account', 'Privacy', 'Chats', 'அரட்டைகள்'],
              'package': 'com.whatsapp',
            },
          ),
          GuidanceStepItem(
            caption: w4,
            speechText: w4,
            labels: const ['Chats', 'அரட்டைகள்', 'चैट'],
            viewIdHints: const ['chats_settings', 'title'],
            roles: const ['text', 'other'],
            expectedAfter: const {
              'any_of_labels': ['Wallpaper', 'Font size', 'வால்பேப்பர்'],
              'package': 'com.whatsapp',
            },
          ),
          GuidanceStepItem(
            caption: w5,
            speechText: w5,
            labels: const ['Wallpaper', 'வால்பேப்பர்', 'वॉलपेपर'],
            viewIdHints: const ['wallpaper', 'pref_wallpaper', 'title'],
            roles: const ['text', 'other'],
            expectedAfter: const {
              'any_of_labels': ['Bright', 'Dark', 'Solid Colors', 'Change'],
              'package': 'com.whatsapp',
            },
          ),
          GuidanceStepItem(
            caption: w6,
            speechText: w6,
            labels: const [
              'Bright',
              'Dark',
              'Solid Colors',
              'Change',
              'My Photos'
            ],
            viewIdHints: const ['change_wallpaper', 'title'],
            roles: const ['button', 'text', 'link_or_row'],
          ),
        ],
      );
    }
    final wantsSettings = (lower.contains('phone') ||
            lower.contains('display') ||
            lower.contains('settings')) &&
        !lower.contains('whatsapp');
    if (!wantsSettings &&
        (lower.contains('whatsapp') ||
            lower.contains('font') ||
            lower.contains('text'))) {
      final s1 = pickLang(lang,
          en: 'Tap on WhatsApp to open it',
          ta: 'WhatsApp-ஐ தட்டவும்',
          hi: 'WhatsApp खोलने के लिए दबाएँ');
      final s2 = pickLang(lang,
          en: 'Tap the three dots at the top right',
          ta: 'மேல் வலதுபுறம் உள்ள மூன்று புள்ளிகளைத் தட்டவும்',
          hi: 'ऊपर दाईं ओर तीन बिंदुओं पर दबाएँ');
      final s3 = pickLang(lang,
          en: 'Tap on Settings',
          ta: 'Settings-ஐத் தட்டவும்',
          hi: 'Settings पर दबाएँ');
      final s4 = pickLang(lang,
          en: 'Tap on Chats', ta: 'Chats-ஐத் தட்டவும்', hi: 'Chats पर दबाएँ');
      final s5 = pickLang(lang,
          en: 'Tap on Font size',
          ta: 'Font size-ஐத் தட்டவும்',
          hi: 'Font size पर दबाएँ');
      final s6 = pickLang(lang,
          en: 'Select Large to increase font size',
          ta: 'Large-ஐத் தேர்ந்தெடுக்கவும்',
          hi: 'फ़ॉन्ट बड़ा करने के लिए Large चुनें');
      return GuidancePlan(
        replyText: pickLang(
          lang,
          en: "Sure! I'll help you increase the font size in WhatsApp.",
          ta: 'சரி! WhatsApp-ல் எழுத்து அளவை பெரிதாக்க உதவுகிறேன்.',
          hi: 'ज़रूर! मैं WhatsApp में फ़ॉन्ट बड़ा करने में मदद करूँगा।',
        ),
        appPackage: 'com.whatsapp',
        launchTargetOnStart: true,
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
            expectedAfter: const {'package': 'com.whatsapp'},
          ),
          GuidanceStepItem(
            caption: s2,
            speechText: s2,
            labels: const [
              'More options',
              'Menu',
              'More',
              'Overflow',
              'மேலும் விருப்பங்கள்',
              'अधिक विकल्प'
            ],
            viewIdHints: const [
              'menuitem_overflow',
              'overflow',
              'more_options',
              'menu'
            ],
            roles: const ['image_button', 'button', 'image'],
            regionHint: 'top_right',
            expectedAfter: const {
              'any_of_labels': ['Settings', 'Linked devices', 'New group', 'அமைப்புகள்'],
              'package': 'com.whatsapp',
            },
          ),
          GuidanceStepItem(
            caption: s3,
            speechText: s3,
            labels: const ['Settings', 'அமைப்புகள்', 'सेटिंग्स'],
            viewIdHints: const ['settings', 'title'],
            roles: const ['text', 'button', 'other'],
            expectedAfter: const {
              'any_of_labels': ['Account', 'Privacy', 'Chats', 'அரட்டைகள்'],
              'package': 'com.whatsapp',
            },
          ),
          GuidanceStepItem(
            caption: s4,
            speechText: s4,
            labels: const ['Chats', 'அரட்டைகள்', 'चैट'],
            viewIdHints: const ['chats_settings', 'title'],
            roles: const ['text', 'other'],
            expectedAfter: const {
              'any_of_labels': ['Font size', 'Chat backup', 'எழுத்து அளவு'],
              'package': 'com.whatsapp',
            },
          ),
          GuidanceStepItem(
            caption: s5,
            speechText: s5,
            labels: const ['Font size', 'எழுத்து அளவு', 'फ़ॉन्ट का आकार'],
            viewIdHints: const ['font_size', 'pref_font_size', 'title'],
            roles: const ['text', 'other'],
            expectedAfter: const {
              'any_of_labels': ['Small', 'Medium', 'Large', 'சிறியது', 'நடுத்தரம்', 'பெரியது'],
              'package': 'com.whatsapp',
            },
          ),
          GuidanceStepItem(
            caption: s6,
            speechText: s6,
            labels: const ['Large', 'பெரியது', 'बड़ा'],
            viewIdHints: const ['font_large'],
            roles: const ['radio', 'text', 'button'],
            expectedAfter: const {
              'row_subtitle': {
                'row_label_any': ['Font size', 'எழுத்து அளவு'],
                'subtitle_any': ['Large', 'பெரியது'],
              },
              'package': 'com.whatsapp',
            },
          ),
        ],
      );
    }
    if (lower.contains('wi-fi') ||
        lower.contains('wifi') ||
        lower.contains('internet')) {
      final s1 = pickLang(lang,
          en: 'Tap on Network & internet',
          ta: 'Network & internet-ஐத் தட்டவும்',
          hi: 'Network & internet पर दबाएँ');
      final s2 = pickLang(lang,
          en: 'Tap on Internet',
          ta: 'Internet-ஐத் தட்டவும்',
          hi: 'Internet पर दबाएँ');
      final s3 = pickLang(lang,
          en: 'Turn on the Wi-Fi switch',
          ta: 'Wi-Fi சுவிட்சை இயக்கவும்',
          hi: 'वाई-फ़ाई स्विच चालू करें');
      return GuidancePlan(
        replyText: pickLang(
          lang,
          en: "Sure! I'll guide you to turn on Wi-Fi in Settings.",
          ta: 'சரி! Settings-ல் Wi-Fi இயக்க வழிகாட்டுகிறேன்.',
          hi: 'ज़रूर! सेटिंग्स में वाई-फ़ाई चालू करने में मदद करूँगा।',
        ),
        appPackage: 'com.android.settings',
        launchTargetOnStart: true,
        completionText: pickLang(lang,
            en: 'Done! Wi-Fi settings ready',
            ta: 'முடிந்தது! Wi-Fi அமைப்பு தயார்',
            hi: 'हो गया! वाई-फ़ाई सेटिंग तैयार है'),
        steps: [
          GuidanceStepItem(
              caption: s1,
              speechText: s1,
              labels: const ['Network & internet', 'Connections', 'Wi-Fi']),
          GuidanceStepItem(
              caption: s2, speechText: s2, labels: const ['Internet', 'Wi-Fi']),
          GuidanceStepItem(
              caption: s3,
              speechText: s3,
              labels: const ['Wi-Fi', 'Use Wi-Fi'],
              roles: const ['switch', 'text']),
        ],
      );
    }
    final inferredPkg = inferAppPackage(message);
    final lowerMsg = message.toLowerCase();
    if (inferredPkg != null &&
        !(inferredPkg == 'com.android.settings' &&
            (lowerMsg.contains('font') ||
                lowerMsg.contains('text') ||
                lowerMsg.contains('display')))) {
      final appName = _displayNameForPackage(inferredPkg);
      final openStep = pickLang(
        lang,
        en: 'Open $appName',
        ta: '$appName-ஐத் திறக்கவும்',
        hi: '$appName खोलें',
      );
      return GuidancePlan(
        replyText: pickLang(
          lang,
          en: 'Sure! Opening $appName for you.',
          ta: 'சரி! $appName-ஐத் திறக்கிறேன்.',
          hi: 'ज़रूर! आपके लिए $appName खोल रहा हूँ।',
        ),
        appPackage: inferredPkg,
        launchTargetOnStart: true,
        completionText: pickLang(
          lang,
          en: 'Done! Opened $appName.',
          ta: 'முடிந்தது! $appName திறக்கப்பட்டது.',
          hi: 'हो गया! $appName खुल गया।',
        ),
        steps: [
          GuidanceStepItem(
            caption: openStep,
            speechText: openStep,
            labels: [appName],
            expectedPackage: inferredPkg,
          ),
        ],
      );
    }

    final d1 = pickLang(lang,
        en: 'Tap on Display',
        ta: 'Display-ஐத் தட்டவும்',
        hi: 'Display पर दबाएँ');
    final d2 = pickLang(lang,
        en: 'Tap on Display size and text',
        ta: 'Display size and text-ஐத் தட்டவும்',
        hi: 'Display size and text पर दबाएँ');
    final d3 = pickLang(lang,
        en: 'Tap on Font size',
        ta: 'Font size-ஐத் தட்டவும்',
        hi: 'Font size पर दबाएँ');
    return GuidancePlan(
      replyText: pickLang(
        lang,
        en: "Sure! Here's how to make phone text bigger in Settings.",
        ta: 'சரி! Phone Settings-ல் எழுத்து அளவை பெரிதாக்கலாம்.',
        hi: 'ज़रूर! फ़ोन सेटिंग्स में टेक्स्ट बड़ा करने में मदद करूँगा।',
      ),
      appPackage: 'com.android.settings',
      launchTargetOnStart: true,
      completionText: pickLang(lang,
          en: 'Done! Text size updated',
          ta: 'முடிந்தது! எழுத்து அளவு மாற்றப்பட்டது',
          hi: 'हो गया! टेक्स्ट का आकार बदल गया'),
      steps: [
        GuidanceStepItem(
            caption: d1,
            speechText: d1,
            labels: const ['Display', 'Display & touch']),
        GuidanceStepItem(caption: d2, speechText: d2, labels: const [
          'Display size and text',
          'Font size',
          'Font size and style'
        ]),
        GuidanceStepItem(
            caption: d3, speechText: d3, labels: const ['Font size']),
      ],
    );
  }
}
