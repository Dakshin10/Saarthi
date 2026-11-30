import 'dart:typed_data';
import 'dart:async';
import 'dart:convert';
import 'package:http/http.dart' as http;
import 'package:shared_preferences/shared_preferences.dart';

import 'app_language.dart';
import 'saarthi_bridge.dart';

enum BackendStatus {
  connected,
  degraded,
  rateLimited,
  unreachable,
}

class CandidateProbeResult {
  const CandidateProbeResult({
    required this.url,
    required this.ok,
    required this.latencyMs,
    this.statusCode,
    this.error,
  });

  final String url;
  final bool ok;
  final int latencyMs;
  final int? statusCode;
  final String? error;
}

class ConnectionDiagnostics {
  const ConnectionDiagnostics({
    required this.candidates,
    required this.status,
    this.activeBase,
    this.readyPayload,
  });

  final List<CandidateProbeResult> candidates;
  final BackendStatus status;
  final String? activeBase;
  final Map<String, dynamic>? readyPayload;
}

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
    this.v2Fields = const {},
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

  /// Guidance Engine v2 step fields passed through untouched to the native
  /// RecipeAdapter (`pre`, `target_spec`, `action`, `expected_dialogs`, ...).
  final Map<String, dynamic> v2Fields;

  /// Step keys forwarded verbatim from a backend/recipe step to the native side.
  static const v2Keys = [
    'pre',
    'target_spec',
    'action',
    'expected_dialogs',
    'timeouts',
    'optional',
    'instructions',
    'assist',
    'disabled_hint',
    'loading_markers',
  ];

  static Map<String, dynamic> pickV2Fields(Map<String, dynamic> step) => {
        for (final k in v2Keys)
          if (step[k] != null) k: step[k],
      };

  Map<String, dynamic> toMap() => {
        ...v2Fields,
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
    this.chips = const [],
    this.completionText = '',
    this.launchTargetOnStart = false,
    this.isGroundedPlan = false,
    this.isLiveAgent = false,
    this.settingsAction,
    this.backendStatus = BackendStatus.connected,
    this.goalPost,
    this.appVersionRange,
  });

  final String replyText;
  final String? appPackage;
  final List<GuidanceStepItem> steps;
  final List<String> chips;
  final String completionText;
  final bool launchTargetOnStart;
  final bool isGroundedPlan;
  final bool isLiveAgent;
  final String? settingsAction;
  final BackendStatus backendStatus;

  /// v2 plan-level verifiable end state, forwarded to the native navigator.
  final Map<String, dynamic>? goalPost;

  /// v2 plan `app_version_range` ({min, max}); the device checks it before guiding.
  final Map<String, dynamic>? appVersionRange;
}

typedef OfflinePackMatcher = Future<Map<String, dynamic>?> Function(
  String query, {
  String? appPackage,
  String language,
});

/// Connects chat utterances to the local / LAN / cloud FastAPI backend,
/// with dynamic PackageManager app resolution + offline Memory Packs if unreachable.
class SaarthiBackendApi {
  SaarthiBackendApi({
    http.Client? client,
    this.isEmulatorOverride,
    this.offlinePackMatcher,
  })  : _client = client ?? http.Client(),
        _prefsLoaded = client != null;

  /// Shared instance so Home/Chat share prewarmed session, custom URL, and unreachable cache.
  static final SaarthiBackendApi shared = SaarthiBackendApi();

  final OfflinePackMatcher? offlinePackMatcher;

  static const String _prefBackendUrlKey = 'saarthi_backend_url';
  static const String _envBaseUrl = String.fromEnvironment('SAARTHI_BASE_URL');
  static const String _legacyEnvBackendUrl =
      String.fromEnvironment('SAARTHI_BACKEND_URL');

  static const Duration _firstProbeTimeout = Duration(milliseconds: 2500);
  static const Duration _probeTimeout = Duration(milliseconds: 1500);
  static const Duration _utteranceTimeout = Duration(milliseconds: 15000);
  static const Duration _unreachableCooldown = Duration(seconds: 3);

  final http.Client _client;
  final bool? isEmulatorOverride;
  String? _customBaseUrl;
  bool _prefsLoaded = false;
  bool? _isEmulatorCached;
  List<Map<String, String>> _installedApps = const [];
  Map<String, dynamic>? _deviceProfile;
  String? _activeBase;
  String? _deviceJwt;
  String? _sessionId;
  AppLanguage? _sessionLang;
  int _eventSeq = 0;
  bool _consentTrace = false;
  bool _visualFallback = false;
  DateTime? _unreachableUntil;
  BackendStatus _status = BackendStatus.unreachable;
  Map<String, dynamic>? _lastReadyPayload;
  Future<void>? _ensureSessionInFlight;

  bool get isInUnreachableCooldown =>
      _unreachableUntil != null && DateTime.now().isBefore(_unreachableUntil!);

  BackendStatus get status => _status;
  Map<String, dynamic>? get lastReadyPayload => _lastReadyPayload;
  String? get customBaseUrl => _customBaseUrl;

  Future<String?> loadCustomBaseUrl() async {
    if (_prefsLoaded) return _customBaseUrl;
    _prefsLoaded = true;
    try {
      final prefs = await SharedPreferences.getInstance()
          .timeout(const Duration(milliseconds: 50));
      final saved = prefs.getString(_prefBackendUrlKey)?.trim();
      _customBaseUrl = (saved != null && saved.isNotEmpty) ? saved : null;
    } catch (_) {
      // SharedPreferences unavailable in isolated unit tests; ignore cleanly.
    }
    return _customBaseUrl;
  }

  Future<void> setCustomBaseUrl(String? url) async {
    final normalized = _normalizeBaseUrl(url);
    _customBaseUrl = normalized;
    _prefsLoaded = true;
    try {
      final prefs = await SharedPreferences.getInstance();
      if (normalized == null) {
        await prefs.remove(_prefBackendUrlKey);
      } else {
        await prefs.setString(_prefBackendUrlKey, normalized);
      }
    } catch (_) {}
    resetConnectionCache();
  }

  static String? _normalizeBaseUrl(String? raw) {
    final trimmed = raw?.trim();
    if (trimmed == null || trimmed.isEmpty) return null;
    final withScheme =
        (trimmed.startsWith('http://') || trimmed.startsWith('https://'))
            ? trimmed
            : 'http://$trimmed';
    return withScheme.replaceFirst(RegExp(r'/+$'), '');
  }

  Future<bool> _detectEmulator() async {
    if (isEmulatorOverride != null) return isEmulatorOverride!;
    if (_isEmulatorCached != null) return _isEmulatorCached!;
    final res = await SaarthiBridge.isEmulator();
    _isEmulatorCached = res;
    return res;
  }

  List<String> effectiveCandidatesSync({required bool isEmulator}) {
    final list = <String>[];
    final custom = _normalizeBaseUrl(_customBaseUrl);
    final envPrimary = _normalizeBaseUrl(_envBaseUrl);
    final envLegacy = _normalizeBaseUrl(_legacyEnvBackendUrl);
    if (custom != null) list.add(custom);
    if (envPrimary != null && !list.contains(envPrimary)) list.add(envPrimary);
    if (envLegacy != null && !list.contains(envLegacy)) list.add(envLegacy);

    final defaults = <String>[
      'http://localhost:8010',
      if (isEmulator) 'http://10.0.2.2:8010',
      'http://localhost:8000',
      if (isEmulator) 'http://10.0.2.2:8000',
    ];
    for (final c in defaults) {
      if (!list.contains(c)) list.add(c);
    }
    return list;
  }

  Future<void> prewarmSession(AppLanguage lang) async {
    try {
      if (_installedApps.isEmpty) {
        _installedApps = await SaarthiBridge.getInstalledApps();
      }
      await _ensureSession(lang);
    } catch (_) {
      // Best-effort warmup; offline handler resolves installed apps cleanly.
    }
  }

  void clearCooldown() {
    _unreachableUntil = null;
  }

  Future<void> onAppResumed(AppLanguage lang) async {
    clearCooldown();
    if (_activeBase == null || _sessionId == null) {
      await prewarmSession(lang);
    }
  }

  void onConnectivityChanged(bool isOnline) {
    if (isOnline) {
      clearCooldown();
    } else {
      _activeBase = null;
      _sessionId = null;
      _status = BackendStatus.unreachable;
    }
  }

  void resetConnectionCache() {
    _unreachableUntil = null;
    _activeBase = null;
    _deviceJwt = null;
    _sessionId = null;
    _sessionLang = null;
    _status = BackendStatus.unreachable;
    _lastReadyPayload = null;
    _ensureSessionInFlight = null;
  }

  void _invalidateActiveHost() {
    _activeBase = null;
    _deviceJwt = null;
    _sessionId = null;
    _sessionLang = null;
    _status = BackendStatus.unreachable;
    _unreachableUntil = DateTime.now().add(_unreachableCooldown);
  }

  void _markConnected(BackendStatus nextStatus) {
    _unreachableUntil = null;
    _status = nextStatus;
  }

  BackendStatus _deriveStatusFromReady(Map<String, dynamic> ready) {
    final checks = ready['checks'];
    if (checks is Map<String, dynamic>) {
      final llm = checks['llm']?.toString() ?? '';
      if (llm == 'rate_limited') {
        return BackendStatus.rateLimited;
      }
      if (llm == 'missing_key' ||
          llm == 'model_unavailable' ||
          llm == 'down') {
        return BackendStatus.degraded;
      }
      if (llm == 'ok' || llm == 'skipped_test') {
        return BackendStatus.connected;
      }
    }
    if (ready['degraded'] == true || ready['status'] == 'degraded') {
      return BackendStatus.degraded;
    }
    return BackendStatus.connected;
  }

  Future<BackendStatus> _refreshReadyState(String base) async {
    try {
      final resp = await _client
          .get(Uri.parse('$base/v1/health/ready'))
          .timeout(_firstProbeTimeout);
      if (resp.statusCode == 429) {
        _markConnected(BackendStatus.rateLimited);
        return BackendStatus.rateLimited;
      }
      if (resp.statusCode >= 200 && resp.statusCode < 300) {
        final decoded = jsonDecode(resp.body);
        if (decoded is Map<String, dynamic>) {
          _lastReadyPayload = decoded;
          final st = _deriveStatusFromReady(decoded);
          _markConnected(st);
          return st;
        }
      }
    } catch (_) {
      // Keep connected if /live passed and /ready had transient hiccup
    }
    _markConnected(BackendStatus.connected);
    return BackendStatus.connected;
  }

  /// Speech-to-text via the backend (Groq Whisper). Returns the transcript or null.
  Future<String?> transcribeVoice(Uint8List wav, AppLanguage lang) async {
    await _ensureSession(lang);
    if (_activeBase == null || _deviceJwt == null) return null;
    try {
      final resp = await _client
          .post(
            Uri.parse('$_activeBase/v1/voice/transcribe?language=${lang.code}'),
            headers: {
              'Content-Type': 'audio/wav',
              'Authorization': 'Bearer $_deviceJwt',
            },
            body: wav,
          )
          .timeout(const Duration(seconds: 25));
      if (resp.statusCode != 200) return null;
      final data = jsonDecode(resp.body) as Map<String, dynamic>;
      final text = (data['text'] as String? ?? '').trim();
      return text.isEmpty ? null : text;
    } catch (_) {
      return null;
    }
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
      if (resp.statusCode == 200) {
        clearCooldown();
        return true;
      }
      if (resp.statusCode >= 500) {
        _invalidateActiveHost();
      }
      return false;
    } catch (_) {
      _invalidateActiveHost();
      return false;
    }
  }

  String? get activeBase => _activeBase;
  String? get deviceJwt => _deviceJwt;
  String? get sessionId => _sessionId;
  int get eventSeq => _eventSeq;

  GuidancePlan offlinePlanFor(String message, AppLanguage lang) =>
      _dynamicOfflineFallback(message, lang, status: _status);

  Future<http.Response> _postUtteranceEvent(
    String message,
    int? targetVerCode,
  ) {
    _eventSeq++;
    return _client
        .post(
          Uri.parse('$_activeBase/v1/sessions/$_sessionId/events'),
          headers: {
            'Content-Type': 'application/json',
            'Authorization': 'Bearer $_deviceJwt',
          },
          body: jsonEncode({
            'event_seq': _eventSeq,
            'type': 'UTTERANCE',
            'utterance': {
              'text': message,
              if (_installedApps.isNotEmpty) 'device_apps': _installedApps,
              if (targetVerCode != null && targetVerCode > 0)
                'target_app_version_code': targetVerCode,
            },
          }),
        )
        .timeout(_utteranceTimeout);
  }

  Future<GuidancePlan> sendUtterance(String message, AppLanguage lang) async {
    if (_installedApps.isEmpty) {
      _installedApps = await SaarthiBridge.getInstalledApps();
    }
    try {
      final matchedLocal = await SaarthiBridge.resolveInstalledApp(message);
      final targetPkg = matchedLocal?['packageName'];
      final targetVerCode = (targetPkg != null && targetPkg.isNotEmpty)
          ? await SaarthiBridge.getAppVersionCode(targetPkg)
          : null;
      await _ensureSession(lang);
      if (_activeBase != null && _deviceJwt != null && _sessionId != null) {
        var resp = await _postUtteranceEvent(message, targetVerCode);

        if (resp.statusCode == 409 ||
            resp.statusCode == 404 ||
            resp.statusCode == 401) {
          if (resp.statusCode == 401) {
            _deviceJwt = null;
          }
          _sessionId = null;
          _eventSeq = 0;
          await _ensureSession(lang);
          if (_activeBase != null && _deviceJwt != null && _sessionId != null) {
            resp = await _postUtteranceEvent(message, targetVerCode);
          }
        }

        if (resp.statusCode == 429) {
          _markConnected(BackendStatus.rateLimited);
          final matched = await SaarthiBridge.resolveInstalledApp(message);
          return await _offlinePlanWithPacks(
            message,
            lang,
            matchedDeviceApp: matched,
            status: BackendStatus.rateLimited,
          );
        }

        if (resp.statusCode == 200) {
          clearCooldown();
          final data = jsonDecode(resp.body) as Map<String, dynamic>;
          final parsed = parseEventResponse(data, message, lang);
          if (parsed != null) {
            final pkg = parsed.appPackage;
            if (pkg != null && pkg.isNotEmpty) {
              unawaited(SaarthiBridge.syncMemoryPack(pkg));
            }
            return parsed;
          }
        } else if (resp.statusCode >= 500) {
          _invalidateActiveHost();
        }
      }
    } catch (_) {
      final base = _activeBase;
      var stillAlive = false;
      if (base != null) {
        try {
          final probe = await _client
              .get(Uri.parse('$base/v1/health/live'))
              .timeout(_probeTimeout);
          stillAlive = probe.statusCode >= 200 && probe.statusCode < 300;
        } catch (_) {
          stillAlive = false;
        }
      }
      if (stillAlive) {
        _sessionId = null;
        _eventSeq = 0;
        _markConnected(
          _status == BackendStatus.rateLimited
              ? BackendStatus.rateLimited
              : BackendStatus.degraded,
        );
      } else {
        // Drop failed cached host immediately so next call re-probes instead of sticking.
        _invalidateActiveHost();
      }
    }
    final matched = await SaarthiBridge.resolveInstalledApp(message);
    return await _offlinePlanWithPacks(
      message,
      lang,
      matchedDeviceApp: matched,
      status: _status,
    );
  }

  Future<GuidancePlan> _offlinePlanWithPacks(
    String message,
    AppLanguage lang, {
    Map<String, String>? matchedDeviceApp,
    BackendStatus status = BackendStatus.unreachable,
  }) async {
    if (_isInformationalQuestion(message) ||
        _isChitchat(message) ||
        _isBareOrUnclear(message)) {
      return GuidancePlan(
        replyText: _statusMessage(status, lang),
        appPackage: null,
        launchTargetOnStart: false,
        backendStatus: status,
        steps: const [],
      );
    }
    final pkgHint = matchedDeviceApp?['packageName'] ??
        inferAppPackage(message, installedApps: _installedApps);
    final matcher = offlinePackMatcher ?? SaarthiBridge.matchOfflineTask;
    final packMatch = await matcher(
      message,
      appPackage: pkgHint,
      language: lang.code,
    );
    if (packMatch != null) {
      final packPkg = (packMatch['packageName'] ?? pkgHint ?? '').toString();
      final goal = (packMatch['goal'] ?? message).toString();
      final rawSteps = (packMatch['steps'] as List<dynamic>? ?? const []);
      final steps = rawSteps
          .whereType<Map<dynamic, dynamic>>()
          .map((s) {
            final cap = (s['caption'] ?? 'Next step').toString();
            final sp = (s['speech'] ?? cap).toString();
            final lbl = (s['targetLabel'] ?? '').toString();
            return GuidanceStepItem(
              caption: cap,
              speechText: sp,
              labels: lbl.isNotEmpty ? [lbl] : [cap],
              expectedPackage: packPkg.isNotEmpty ? packPkg : null,
            );
          })
          .toList();
      final compatible =
          !_hasDirectionConflict(message, goal, steps) &&
          (pkgHint == null || packPkg.isEmpty || pkgHint == packPkg);
      if (compatible && steps.isNotEmpty && packPkg.isNotEmpty) {
        return GuidancePlan(
          replyText: goal,
          appPackage: packPkg,
          launchTargetOnStart: true,
          isLiveAgent: false,
          backendStatus: status,
          completionText: pickLang(
            lang,
            en: 'Done: $goal.',
            ta: 'முடிந்தது: $goal.',
            hi: 'पूरा हुआ: $goal।',
          ),
          steps: steps,
        );
      }
    }
    return _dynamicOfflineFallback(
      message,
      lang,
      matchedDeviceApp: matchedDeviceApp,
      status: status,
    );
  }

  Future<ConnectionDiagnostics> diagnoseConnections(AppLanguage lang) async {
    await loadCustomBaseUrl();
    final isEmu = await _detectEmulator();
    final candidates = effectiveCandidatesSync(isEmulator: isEmu);
    final results = <CandidateProbeResult>[];
    String? reachableUrl;

    for (final base in candidates) {
      final sw = Stopwatch()..start();
      try {
        final resp = await _client
            .get(Uri.parse('$base/v1/health/live'))
            .timeout(_firstProbeTimeout);
        sw.stop();
        final ok = resp.statusCode >= 200 && resp.statusCode < 300;
        if (ok && reachableUrl == null) {
          reachableUrl = base;
        }
        results.add(
          CandidateProbeResult(
            url: base,
            ok: ok,
            latencyMs: sw.elapsedMilliseconds,
            statusCode: resp.statusCode,
          ),
        );
      } catch (e) {
        sw.stop();
        results.add(
          CandidateProbeResult(
            url: base,
            ok: false,
            latencyMs: sw.elapsedMilliseconds,
            error: e.runtimeType.toString(),
          ),
        );
      }
    }

    Map<String, dynamic>? ready;
    var finalStatus = BackendStatus.unreachable;
    if (reachableUrl != null) {
      _activeBase = reachableUrl;
      await SaarthiBridge.setBackendBaseUrl(reachableUrl);
      finalStatus = await _refreshReadyState(reachableUrl);
      ready = _lastReadyPayload;
      if (_sessionId == null) {
        await prewarmSession(lang);
      }
    } else {
      _invalidateActiveHost();
    }

    return ConnectionDiagnostics(
      candidates: results,
      status: finalStatus,
      activeBase: reachableUrl,
      readyPayload: ready,
    );
  }

  static const Map<String, String> _knownAppPackages = {
    'whatsapp business': 'com.whatsapp.w4b',
    'wa business': 'com.whatsapp.w4b',
    'youtube music': 'com.google.android.apps.youtube.music',
    'yt music': 'com.google.android.apps.youtube.music',
    'phone settings': 'com.android.settings',
    'display settings': 'com.android.settings',
    'display font': 'com.android.settings',
    'phone display': 'com.android.settings',
    'whatsapp': 'com.whatsapp',
    'instagram': 'com.instagram.android',
    'threads': 'com.instagram.barcelona',
    'spotify': 'com.spotify.music',
    'telegram': 'org.telegram.messenger',
    'flipkart': 'com.flipkart.android',
    'amazon': 'in.amazon.mShop.android.shopping',
    'swiggy': 'in.swiggy.android',
    'zomato': 'com.application.zomato',
    'uber': 'com.ubercab',
    'rapido': 'com.rapido.passenger',
    'linkedin': 'com.linkedin.android',
    'discord': 'com.discord',
    'reddit': 'com.reddit.frontpage',
    'notion': 'notion.id',
    'twitter': 'com.twitter.android',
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
    'phone app': 'com.google.android.dialer',
    'dialer': 'com.google.android.dialer',
    'phone': 'com.google.android.dialer',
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

  static final RegExp _settingsPhrasePattern = RegExp(
    r'(\bwi-?fi\b|\bbluetooth\b|\bhotspot\b|\bairplane\b)',
    caseSensitive: false,
  );

  static String? inferAppPackage(
    String query, {
    List<Map<String, String>> installedApps = const [],
  }) {
    final lower = query.toLowerCase();
    final knownEntries = _knownAppPackages.entries.toList()
      ..sort((a, b) => b.key.length.compareTo(a.key.length));
    for (final entry in knownEntries) {
      if (entry.key == 'phone') continue;
      final keyword = entry.key;
      final pattern =
          RegExp('(^|[^a-z0-9])${RegExp.escape(keyword)}([^a-z0-9]|\$)');
      if (pattern.hasMatch(lower)) {
        return entry.value;
      }
    }
    if (_settingsPhrasePattern.hasMatch(lower)) {
      return 'com.android.settings';
    }
    if (installedApps.isNotEmpty) {
      final sorted = List<Map<String, String>>.from(installedApps)
        ..sort((a, b) =>
            (b['label'] ?? '').length.compareTo((a['label'] ?? '').length));
      for (final app in sorted) {
        final label = (app['label'] ?? '').trim().toLowerCase();
        final pkg = (app['packageName'] ?? '').trim();
        if (label.length < 2 || pkg.isEmpty) continue;
        final pattern =
            RegExp('(^|[^a-z0-9])${RegExp.escape(label)}([^a-z0-9]|\$)');
        if (pattern.hasMatch(lower)) {
          return pkg;
        }
      }
    }
    if (RegExp(r'(^|[^a-z0-9])phone([^a-z0-9]|$)').hasMatch(lower)) {
      return 'com.google.android.dialer';
    }
    if (lower.contains('wa ')) return 'com.whatsapp';
    return null;
  }

  static bool _isInformationalQuestion(String query) {
    final trimmed = query.trim();
    if (trimmed.isEmpty) return false;
    final lower = trimmed.toLowerCase();
    if (RegExp(
      r'^(\s*(is|are|what|why|how\s+does|how\s+do|when|where|which|who|should|could|would|does|do)\b|\bvs\b|\bbetter than\b|\bsafe-?aa\b|\billaaya\b|\bepdi\b|\benna seiyum\b|\bkaise kaam\b|\bkya\b)',
      caseSensitive: false,
    ).hasMatch(lower)) {
      return !RegExp(r'^\s*(open|turn|switch|enable|disable|increase|decrease)\b')
          .hasMatch(lower);
    }
    if (trimmed.endsWith('?') ||
        trimmed.endsWith('？') ||
        trimmed.contains('என்றால் என்ன') ||
        trimmed.contains('பாதுகாப்பானதா') ||
        trimmed.contains('सुरक्षित') ||
        trimmed.contains('क्या होता है')) {
      return !RegExp(r'^\s*(open|turn|switch|enable|disable|increase|decrease)\b')
          .hasMatch(lower);
    }
    return false;
  }

  static bool _isChitchat(String query) => RegExp(
        r'^\s*(hello|hi|hey|good morning|good afternoon|good evening|thank you|thanks|vanakkam|nandri|namaste|dhanyavaad|shukriya|வணக்கம்|நன்றி.*|नमस्ते|धन्यवाद.*)[!.,?]*\s*$',
        caseSensitive: false,
      ).hasMatch(query.trim());

  static bool _isBareOrUnclear(String query) {
    final trimmed = query.trim();
    if (trimmed.isEmpty || _isInformationalQuestion(trimmed) || _isChitchat(trimmed)) {
      return false;
    }
    final words = trimmed.split(RegExp(r'\s+'));
    final hasAction = RegExp(
      r'(\b(open|launch|start|turn|switch|enable|disable|increase|decrease|make|change|set|adjust|show|play|send|call|mute|unmute|kholo?|kholein|chalu|bandh?|bada|chota|kammi|kam|perusa|chinna|pannu|pannunga|seiyavum|aana|nirutthu|off|on)\b|திற|மாற்று|பெரித|சிறித|ஆன்|அணை|இயக்க|நிறுத்து|खोल|बंद|चालू|बड़ा|छोटा|कम|बदल)',
      caseSensitive: false,
    ).hasMatch(trimmed);
    final hasSetting = RegExp(
      r'(\b(wi-?fi|bluetooth|dark mode|captions?|font size|text size|font|notifications?|hotspot|airplane|battery|brightness|wallpaper|theme)\b|எழுத்து\s*அளவு|கேப்ஷன்|फ़ॉन्ट|कैप्शन)',
      caseSensitive: false,
    ).hasMatch(trimmed);
    final hasApp = inferAppPackage(trimmed) != null;
    if (hasApp && !hasAction && !hasSetting && words.length <= 3) {
      return true;
    }
    if (!hasApp && !hasSetting) {
      return true;
    }
    return false;
  }

  static String? _extractDirection(String text) {
    final lower = text.toLowerCase();
    if (RegExp(r'\b(turn off|switch off|disable|off|bandh?|nirutth\w*)\b|अணை|நிறுத்து|बंद')
        .hasMatch(lower)) {
      return 'off';
    }
    if (RegExp(r'\b(turn on|switch on|enable|chalu|aana|on)\b|ஆன்|இயக்க|चालू')
        .hasMatch(lower)) {
      return 'on';
    }
    if (RegExp(r'\b(decrease|smaller|reduce|chota|kammi|kam|chinna)\b|சிறித|कम|छोटा')
        .hasMatch(lower)) {
      return 'decrease';
    }
    if (RegExp(r'\b(increase|larger|bigger|bada|perusa)\b|பெரித|बड़ा')
        .hasMatch(lower)) {
      return 'increase';
    }
    return null;
  }

  static bool _hasDirectionConflict(
    String message,
    String candidateGoal,
    List<GuidanceStepItem> steps,
  ) {
    final reqDir = _extractDirection(message);
    if (reqDir == null) return false;
    final candText = '$candidateGoal ${steps.map((s) => s.caption).join(' ')}';
    final candDir = _extractDirection(candText);
    if (candDir == null) return false;
    return candDir != reqDir;
  }

  static const Set<String> _genericPackageSegments = {
    'com',
    'org',
    'net',
    'in',
    'io',
    'ai',
    'android',
    'app',
    'apps',
    'mobile',
    'client',
    'google',
    'sec',
    'samsung',
  };

  String _displayNameForPackage(String packageName) {
    for (final app in _installedApps) {
      if ((app['packageName'] ?? '').trim() == packageName) {
        final label = (app['label'] ?? '').trim();
        if (label.isNotEmpty) return label;
      }
    }
    switch (packageName) {
      case 'com.whatsapp':
      case 'com.whatsapp.w4b':
        return 'WhatsApp';
      case 'com.instagram.android':
        return 'Instagram';
      case 'com.instagram.barcelona':
        return 'Threads';
      case 'com.spotify.music':
        return 'Spotify';
      case 'org.telegram.messenger':
        return 'Telegram';
      case 'com.twitter.android':
        return 'X';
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
        final parts = packageName
            .split('.')
            .map((p) => p.trim())
            .where((p) => p.isNotEmpty)
            .toList();
        final meaningful = parts
            .where((p) => !_genericPackageSegments.contains(p.toLowerCase()))
            .toList();
        final chosen = meaningful.isNotEmpty
            ? meaningful.last
            : (parts.isNotEmpty ? parts.last : packageName);
        if (chosen.isEmpty) return packageName;
        return chosen[0].toUpperCase() + chosen.substring(1);
    }
  }

  static String? _regionHintForStepText(String stepLower) {
    if (stepLower.contains('top right') || stepLower.contains('three dots')) {
      return 'top_right';
    }
    if (stepLower.contains('top left')) {
      return 'top_left';
    }
    if (stepLower.contains('bottom')) {
      return 'bottom_center';
    }
    return null;
  }

  static List<String> extractStepLabels(String stepText) {
    final labels = <String>[];
    void addLabel(String raw) {
      final t = raw.trim();
      if (t.isNotEmpty && !labels.any((x) => x.toLowerCase() == t.toLowerCase())) {
        labels.add(t);
      }
    }

    final trimmed = stepText.trim();
    if (trimmed.isEmpty) return labels;

    // Extract any explicitly quoted phrases first (e.g. Tap "Not now" or 'Chats')
    for (final m in RegExp(r'''["']([^"']{2,40})["']''').allMatches(trimmed)) {
      addLabel(m.group(1) ?? '');
    }

    var core = trimmed
        .replaceFirst(
          RegExp(
            r'^(tap|click|select|press|open|choose|find|look\s+for|go\s+to|navigate\s+to)\s+(on\s+)?(the\s+)?',
            caseSensitive: false,
          ),
          '',
        )
        .replaceAll(
          RegExp(r'\s+(at|in|on|from|near)\s+the\s+(top|bottom|left|right|corner).*$', caseSensitive: false),
          '',
        )
        .replaceAll(RegExp(r'\s*\([^)]*\)\s*$'), '')
        .replaceAll(RegExp(r'''^["']|["']$'''), '')
        .trim();

    final parts = core.contains('/') ? core.split('/') : [core];
    for (final rawPart in parts) {
      var part = rawPart
          .trim()
          .replaceAll(RegExp(r'''^["']|["']$'''), '')
          .replaceAll(
            RegExp(r'\s+(icon|button|tab|option|switch|toggle)$', caseSensitive: false),
            '',
          )
          .trim();
      if (part.split(RegExp(r'\s+')).length >= 2) {
        part = part
            .replaceAll(RegExp(r'\s+menu$', caseSensitive: false), '')
            .trim();
      }
      if (part.isNotEmpty) {
        addLabel(part);
      }
    }

    addLabel(trimmed);
    return labels;
  }

  static List<String> _labelsForHighLevelStep(String stepText) =>
      extractStepLabels(stepText);

  GuidancePlan? parseEventResponse(
    Map<String, dynamic> data,
    String message,
    AppLanguage lang,
  ) {
    final directive = (data['directive'] as Map<String, dynamic>?) ?? {};
    final directiveType = directive['type']?.toString() ?? '';
    final directiveChips = ((directive['chips'] as List<dynamic>?) ?? const [])
        .map((e) => e.toString().trim())
        .where((s) => s.isNotEmpty)
        .toList();
    final directiveCaption = (directive['caption_text'] as String?) ??
        (directive['speech_text'] as String?);
    final captionLower = (directiveCaption ?? '').toLowerCase();
    final isQuickMode = captionLower.contains('quick guide mode') ||
        captionLower.contains('rate limit');
    if (isQuickMode && _status == BackendStatus.connected) {
      _status = BackendStatus.rateLimited;
    }

    final reply = directiveCaption ??
        pickLang(
          lang,
          en: "Let's walk through this together.",
          ta: 'இதை படிப்படியாகச் செய்வோம்.',
          hi: 'चलिए इसे साथ में कदम-दर-कदम करते हैं।',
        );
    final serverLiveActive = data['live_agent_active'] == true;
    final settingsAction = data['settings_action'] as String?;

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
            v2Fields: GuidanceStepItem.pickV2Fields(step),
          );
        }).toList();
        final appPkg = (planMap['app_package'] as String?) ??
            (data['app_package'] as String?) ??
            inferAppPackage(message, installedApps: _installedApps);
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
          launchTargetOnStart: appPkg != null || settingsAction != null,
          isLiveAgent: serverLiveActive,
          settingsAction: settingsAction,
          backendStatus: _status,
          goalPost: planMap['goal_post'] as Map<String, dynamic>?,
          appVersionRange: planMap['app_version_range'] is Map
              ? Map<String, dynamic>.from(planMap['app_version_range'] as Map)
              : null,
        );
      }
    }

    final rawHighLevel = data['high_level_plan'];
    if (rawHighLevel is List && rawHighLevel.isNotEmpty) {
      final firstText = rawHighLevel.first.toString();
      final appPkg = (data['app_package'] as String?) ??
          inferAppPackage(message, installedApps: _installedApps) ??
          inferAppPackage(firstText, installedApps: _installedApps);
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
          labels: _labelsForHighLevelStep(stepText),
          regionHint: _regionHintForStepText(stepLower),
          expectedPackage: isFirstOpen ? appPkg : null,
          expectedAfter:
              isFirstOpen && appPkg != null ? {'package': appPkg} : null,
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
        launchTargetOnStart: appPkg != null || settingsAction != null,
        isGroundedPlan: true,
        isLiveAgent: true,
        settingsAction: settingsAction,
        backendStatus: _status,
      );
    }

    if (directiveType == 'ASK' ||
        directiveType == 'HOLD' ||
        _isInformationalQuestion(message) ||
        (directiveType == 'SPEAK' && data['app_package'] == null) ||
        (!serverLiveActive && data['app_package'] == null)) {
      return GuidancePlan(
        replyText: reply,
        appPackage: null,
        steps: const [],
        chips: directiveType == 'ASK' ? directiveChips : const [],
        launchTargetOnStart: false,
        backendStatus: _status,
      );
    }

    final inferredPkg = (data['app_package'] as String?) ??
        inferAppPackage(message, installedApps: _installedApps);
    if (inferredPkg != null || settingsAction != null) {
      final effectivePkg = inferredPkg ?? 'com.android.settings';
      final appName = _displayNameForPackage(effectivePkg);
      final openStep = pickLang(
        lang,
        en: 'Open $appName',
        ta: '$appName-ஐத் திறக்கவும்',
        hi: '$appName खोलें',
      );
      return GuidancePlan(
        replyText: reply,
        appPackage: effectivePkg,
        steps: [
          GuidanceStepItem(
            caption: openStep,
            speechText: openStep,
            labels: [appName],
            expectedPackage: effectivePkg,
          ),
        ],
        completionText: pickLang(
          lang,
          en: 'Done! Opened $appName.',
          ta: 'முடிந்தது! $appName திறக்கப்பட்டது.',
          hi: 'हो गया! $appName खुल गया।',
        ),
        launchTargetOnStart: true,
        isLiveAgent: true,
        settingsAction: settingsAction,
        backendStatus: _status,
      );
    }

    if (directiveCaption != null && directiveCaption.trim().isNotEmpty) {
      return GuidancePlan(
        replyText: directiveCaption.trim(),
        appPackage: null,
        steps: const [],
        launchTargetOnStart: false,
        backendStatus: _status,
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
    if (_sessionId != null && _deviceJwt != null && _activeBase != null) {
      if (_sessionLang != lang) {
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
          clearCooldown();
        } catch (_) {
          _invalidateActiveHost();
          return;
        }
      }
      return;
    }

    await loadCustomBaseUrl();

    if (isInUnreachableCooldown) {
      return;
    }

    final isEmu = await _detectEmulator();
    final candidates = effectiveCandidatesSync(isEmulator: isEmu);
    final timeout = _activeBase == null ? _firstProbeTimeout : _probeTimeout;
    final winnerBase = await _probeFirstReachableBase(candidates, timeout);
    if (winnerBase == null) {
      _invalidateActiveHost();
      return;
    }

    _activeBase = winnerBase;
    await SaarthiBridge.setBackendBaseUrl(winnerBase);
    final reg = await _registerAndCreateSession(winnerBase, lang, timeout);
    if (!reg) {
      _invalidateActiveHost();
      return;
    }
    await _refreshReadyState(winnerBase);
  }

  Future<bool> _registerAndCreateSession(
    String base,
    AppLanguage lang,
    Duration timeout,
  ) async {
    try {
      _deviceProfile ??= await SaarthiBridge.getDeviceProfile();
      final profile = _deviceProfile;
      final deviceModel = profile?['deviceModel']?.toString();
      final oemFamily = profile?['oemFamily']?.toString();
      final osSkin = profile?['osSkin']?.toString();
      final osBuild = profile?['osBuild']?.toString();
      final uiLocale = (profile?['uiLocale']?.toString().isNotEmpty ?? false)
          ? profile!['uiLocale'].toString()
          : lang.code;
      final androidSdk = profile?['androidSdk'] is int
          ? profile!['androidSdk'] as int
          : int.tryParse(profile?['androidSdk']?.toString() ?? '');

      final reg = await _client
          .post(
            Uri.parse('$base/v1/devices/register'),
            headers: {'Content-Type': 'application/json'},
            body: jsonEncode({
              'app_version': '0.1.0',
              'platform': 'android',
              'locale': lang.code,
              if (androidSdk != null) 'android_sdk': androidSdk,
              if (deviceModel != null && deviceModel.isNotEmpty)
                'device_model': deviceModel,
              if (oemFamily != null && oemFamily.isNotEmpty)
                'oem_family': oemFamily,
              if (osSkin != null && osSkin.isNotEmpty) 'os_skin': osSkin,
              if (osBuild != null && osBuild.isNotEmpty) 'os_build': osBuild,
            }),
          )
          .timeout(timeout);
      if (reg.statusCode != 201) return false;
      final token = (jsonDecode(reg.body)
          as Map<String, dynamic>)['device_token'] as String?;
      if (token == null) return false;
      _deviceJwt = token;

      final sess = await _client
          .post(
            Uri.parse('$base/v1/sessions'),
            headers: {
              'Content-Type': 'application/json',
              'Authorization': 'Bearer $_deviceJwt',
            },
            body: jsonEncode({
              'entry_point': 'chat_msg',
              'ui_locale': uiLocale,
              if (oemFamily != null && oemFamily.isNotEmpty)
                'oem_family': oemFamily,
              if (osSkin != null && osSkin.isNotEmpty) 'os_skin': osSkin,
              if (osBuild != null && osBuild.isNotEmpty) 'os_build': osBuild,
            }),
          )
          .timeout(timeout);
      if (sess.statusCode == 201) {
        _sessionId = (jsonDecode(sess.body)
            as Map<String, dynamic>)['session_id'] as String?;
        _sessionLang = lang;
        clearCooldown();
        return _sessionId != null;
      }
      return false;
    } catch (_) {
      return false;
    }
  }

  Future<String?> _probeFirstReachableBase(
    List<String> candidates,
    Duration timeout,
  ) {
    final completer = Completer<String?>();
    var remaining = candidates.length;
    if (remaining == 0) {
      completer.complete(null);
      return completer.future;
    }

    for (final base in candidates) {
      () async {
        try {
          final resp = await _client
              .get(Uri.parse('$base/v1/health/live'))
              .timeout(timeout);
          if (resp.statusCode >= 200 &&
              resp.statusCode < 300 &&
              !completer.isCompleted) {
            completer.complete(base);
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

  String _statusMessage(
    BackendStatus status,
    AppLanguage lang, {
    String? appName,
  }) {
    if (status == BackendStatus.connected) {
      return pickLang(
        lang,
        en: appName != null
            ? 'Opening $appName with quick guide.'
            : 'Connected — please try asking your request again.',
        ta: appName != null
            ? 'விரைவு வழிகாட்டியுடன் $appName திறக்கிறது.'
            : 'இணைக்கப்பட்டது — உங்கள் கோரிக்கையை மீண்டும் கேட்கவும்.',
        hi: appName != null
            ? 'क्विक गाइड के साथ $appName खोल रहा हूँ।'
            : 'कनेक्टेड है — कृपया अपना अनुरोध फिर से पूछें।',
      );
    }
    if (status == BackendStatus.degraded) {
      return pickLang(
        lang,
        en: appName != null
            ? 'Quick guide mode (AI unavailable right now). Opening $appName.'
            : 'Quick guide mode — AI is unavailable right now, so saved guides and app opening still work.',
        ta: appName != null
            ? 'விரைவு வழிகாட்டி முறை (AI இப்போது கிடைக்கவில்லை). $appName திறக்கிறது.'
            : 'விரைவு வழிகாட்டி முறை — AI இப்போது கிடைக்கவில்லை, சேமித்த வழிகாட்டிகள் வேலை செய்யும்.',
        hi: appName != null
            ? 'क्विक गाइड मोड (AI अभी उपलब्ध नहीं है)। $appName खोल रहा हूँ।'
            : 'क्विक गाइड मोड — AI अभी उपलब्ध नहीं है, लेकिन सहेजी गई गाइड काम करेंगी।',
      );
    }
    if (status == BackendStatus.rateLimited) {
      return pickLang(
        lang,
        en: appName != null
            ? 'AI is busy right now — using quick guide mode to open $appName.'
            : 'AI is temporarily rate limited — using quick guide mode.',
        ta: appName != null
            ? 'AI இப்போது பிஸியாக உள்ளது — விரைவு வழிகாட்டியில் $appName திறக்கிறது.'
            : 'AI தற்காலிக வரம்பில் உள்ளது — விரைவு வழிகாட்டி முறையில் உள்ளது.',
        hi: appName != null
            ? 'AI अभी व्यस्त है — क्विक गाइड मोड में $appName खोल रहा हूँ।'
            : 'AI अस्थायी रूप से सीमित है — क्विक गाइड मोड सक्रिय है।',
      );
    }
    return pickLang(
      lang,
      en: appName != null
          ? "Saarthi server is not connected, so I'm opening $appName. Check connection for live step-by-step guidance."
          : 'Saarthi server is not connected. Set the Server URL in Preferences or check your internet to guide dynamically.',
      ta: appName != null
          ? 'சாரதி சர்வர் இணைக்கப்படவில்லை, $appName-ஐத் திறக்கிறேன். நேரடி வழிகாட்டலுக்கு இணைப்பைச் சரிபார்க்கவும்.'
          : 'சாரதி சர்வர் இணைக்கப்படவில்லை. Settings-ல் Server URL அல்லது இணையத்தைச் சரிபார்க்கவும்.',
      hi: appName != null
          ? 'सारथी सर्वर जुड़ा नहीं है, इसलिए $appName खोल रहा हूँ। लाइव गाइड के लिए कनेक्शन जाँचें।'
          : 'सारथी सर्वर जुड़ा नहीं है। Preferences में Server URL या इंटरनेट जाँचें।',
    );
  }

  GuidancePlan _dynamicOfflineFallback(
    String message,
    AppLanguage lang, {
    Map<String, String>? matchedDeviceApp,
    BackendStatus status = BackendStatus.unreachable,
  }) {
    if (_isInformationalQuestion(message) ||
        _isChitchat(message) ||
        _isBareOrUnclear(message)) {
      return GuidancePlan(
        replyText: _statusMessage(status, lang),
        appPackage: null,
        launchTargetOnStart: false,
        backendStatus: status,
        steps: const [],
      );
    }
    final pkg = matchedDeviceApp?['packageName'] ??
        inferAppPackage(message, installedApps: _installedApps);
    final settingsAction = matchedDeviceApp?['settingsAction'];
    if (pkg != null || settingsAction != null) {
      final effectivePkg = pkg ?? 'com.android.settings';
      final appName =
          matchedDeviceApp?['label'] ?? _displayNameForPackage(effectivePkg);
      final openStep = pickLang(
        lang,
        en: 'Open $appName',
        ta: '$appName-ஐத் திறக்கவும்',
        hi: '$appName खोलें',
      );
      return GuidancePlan(
        replyText: _statusMessage(status, lang, appName: appName),
        appPackage: effectivePkg,
        settingsAction: settingsAction,
        launchTargetOnStart: true,
        isLiveAgent: true,
        backendStatus: status,
        completionText: pickLang(
          lang,
          en: 'Opened $appName.',
          ta: '$appName திறக்கப்பட்டது.',
          hi: '$appName खुल गया।',
        ),
        steps: [
          GuidanceStepItem(
            caption: openStep,
            speechText: openStep,
            labels: [appName],
            expectedPackage: effectivePkg,
          ),
        ],
      );
    }

    return GuidancePlan(
      replyText: _statusMessage(status, lang),
      appPackage: null,
      launchTargetOnStart: false,
      backendStatus: status,
      steps: const [],
    );
  }
}
