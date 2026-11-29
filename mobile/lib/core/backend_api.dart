import 'dart:convert';
import 'package:flutter/foundation.dart';
import 'package:http/http.dart' as http;

import 'app_language.dart';
import 'offline_recipes.g.dart';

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

  static final SaarthiBackendApi shared = SaarthiBackendApi();

  String? _activeBase;
  String? _deviceJwt;
  String? _sessionId;
  int _eventSeq = 0;

  String? get activeBase => _activeBase;
  String? get deviceJwt => _deviceJwt;
  String? get sessionId => _sessionId;
  int get eventSeq => _eventSeq;

  /// Ensures device registration and an active backend session before starting Wispr voice capture.
  Future<bool> ensureReady() async {
    await _ensureSession();
    return _activeBase != null && _deviceJwt != null;
  }

  Future<GuidancePlan> sendUtterance(
    String message,
    AppLanguage lang, {
    String? sttProvider,
  }) async {
    try {
      await _ensureSession();
      if (_activeBase != null && _deviceJwt != null && _sessionId != null) {
        _eventSeq++;
        final utterancePayload = <String, dynamic>{'text': message};
        if (sttProvider != null && sttProvider.isNotEmpty) {
          utterancePayload['stt_provider'] = sttProvider;
        }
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
                'utterance': utterancePayload,
              }),
            )
            .timeout(const Duration(seconds: 5));

        if (resp.statusCode == 200) {
          final data = jsonDecode(resp.body) as Map<String, dynamic>;
          final directive = (data['directive'] as Map<String, dynamic>?) ?? {};
          final reply = (directive['caption_text'] as String?) ??
              (directive['speech_text'] as String?) ??
              OfflineRecipes.match(message, lang).replyText;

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
    return OfflineRecipes.match(message, lang);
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
}
