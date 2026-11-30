import 'package:flutter/material.dart';

import '../../core/app_language.dart';
import '../../core/backend_api.dart';
import '../../core/saarthi_bridge.dart';

/// Preferences screen (P4) — language selection (English / Tamil / Hindi),
/// speech rate, caption script, echo, visual fallback (off), share contact names (off),
/// and backend Server URL configuration for live AI navigation on physical phones.
class PreferencesScreen extends StatefulWidget {
  const PreferencesScreen({super.key});

  @override
  State<PreferencesScreen> createState() => _PreferencesScreenState();
}

class _PreferencesScreenState extends State<PreferencesScreen> {
  final TextEditingController _serverController = TextEditingController();
  double _speechRate = 0.85;
  String _captionScript = 'native';
  bool _echoEnabled = true;
  bool _visualFallback = false;
  bool _shareContactNames = false;
  String? _serverStatus;
  ConnectionDiagnostics? _diagnostics;
  bool _testingConnection = false;

  @override
  void initState() {
    super.initState();
    SaarthiBackendApi.shared.loadCustomBaseUrl().then((saved) {
      if (!mounted) return;
      if (saved != null) {
        _serverController.text = saved;
      }
    });
  }

  @override
  void dispose() {
    _serverController.dispose();
    super.dispose();
  }

  Future<void> _saveServerUrl(AppLanguage lang) async {
    await SaarthiBackendApi.shared.setCustomBaseUrl(_serverController.text);
    await _runConnectionDiagnostics(lang);
  }

  Future<void> _runConnectionDiagnostics(AppLanguage lang) async {
    setState(() => _testingConnection = true);
    final diag = await SaarthiBackendApi.shared.diagnoseConnections(lang);
    if (!mounted) return;
    setState(() {
      _testingConnection = false;
      _diagnostics = diag;
      if (diag.activeBase != null) {
        final modeLabel = switch (diag.status) {
          BackendStatus.connected => 'Connected',
          BackendStatus.degraded => 'Connected (quick guide mode — AI degraded)',
          BackendStatus.rateLimited => 'Connected (rate limited)',
          BackendStatus.unreachable => 'Unreachable',
        };
        _serverStatus = '$modeLabel: ${diag.activeBase}';
      } else {
        _serverStatus = pickLang(
          lang,
          en: 'Server unreachable on all candidates',
          ta: 'எந்த முகவரியிலும் சர்வர் கிடைக்கவில்லை',
          hi: 'किसी भी पते पर सर्वर उपलब्ध नहीं है',
        );
      }
    });
  }

  @override
  Widget build(BuildContext context) {
    return ValueListenableBuilder<AppLanguage>(
      valueListenable: appLanguage,
      builder: (context, lang, _) {
        return Scaffold(
          appBar: AppBar(
            title: Text(pickLang(lang, en: 'Preferences', ta: 'அமைப்புகள்', hi: 'सेटिंग्स')),
          ),
          body: ListView(
            padding: const EdgeInsets.all(16),
            children: [
              Card(
                child: Padding(
                  padding: const EdgeInsets.all(16),
                  child: LanguageSelectorSection(
                    selected: lang,
                    onChanged: (selected) => appLanguage.setLanguage(selected),
                  ),
                ),
              ),
              const SizedBox(height: 8),
              ListTile(
                title: Text(
                  pickLang(
                    lang,
                    en: 'Speech rate: ${_speechRate.toStringAsFixed(2)}x',
                    ta: 'பேச்சு வேகம்: ${_speechRate.toStringAsFixed(2)}x',
                    hi: 'बोलने की गति: ${_speechRate.toStringAsFixed(2)}x',
                  ),
                ),
                subtitle: Slider(
                  value: _speechRate,
                  min: 0.6,
                  max: 1.2,
                  divisions: 6,
                  onChanged: (v) => setState(() => _speechRate = v),
                ),
              ),
              ListTile(
                title: Text(
                  pickLang(lang, en: 'Caption script', ta: 'எழுத்து முறை', hi: 'कैप्शन लिपि'),
                ),
                trailing: DropdownButton<String>(
                  value: _captionScript,
                  items: [
                    DropdownMenuItem(
                      value: 'native',
                      child: Text(lang.nativeName),
                    ),
                    const DropdownMenuItem(value: 'latin', child: Text('Romanized')),
                    const DropdownMenuItem(value: 'english', child: Text('English')),
                  ],
                  onChanged: (v) => setState(() => _captionScript = v ?? 'native'),
                ),
              ),
              SwitchListTile(
                title: Text(
                  pickLang(
                    lang,
                    en: 'Confirm before starting (Echo)',
                    ta: 'தொடங்கும் முன் உறுதி செய்',
                    hi: 'शुरू करने से पहले पुष्टि करें',
                  ),
                ),
                value: _echoEnabled,
                onChanged: (v) => setState(() => _echoEnabled = v),
              ),
              SwitchListTile(
                title: Text(
                  pickLang(
                    lang,
                    en: 'Visual fallback (opt-in)',
                    ta: 'காட்சி உதவி (விருப்பம்)',
                    hi: 'विज़ुअल फ़ॉलबैक (वैकल्पिक)',
                  ),
                ),
                subtitle: Text(
                  pickLang(
                    lang,
                    en: 'Off by default. Never used on sensitive screens.',
                    ta: 'இயல்பாக அணைக்கப்பட்டது. முக்கிய திரைகளில் பயன்படாது.',
                    hi: 'डिफ़ॉल्ट रूप से बंद। संवेदनशील स्क्रीन पर कभी उपयोग नहीं।',
                  ),
                ),
                value: _visualFallback,
                onChanged: (v) => setState(() => _visualFallback = v),
              ),
              SwitchListTile(
                title: Text(
                  pickLang(
                    lang,
                    en: 'Share contact names',
                    ta: 'தொடர்பு பெயர்களை பகிர்',
                    hi: 'संपर्क नाम साझा करें',
                  ),
                ),
                subtitle: Text(
                  pickLang(
                    lang,
                    en: 'Off by default (privacy protection).',
                    ta: 'இயல்பாக அணைக்கப்பட்டது (தனியுரிமை பாதுகாப்பு).',
                    hi: 'डिफ़ॉल्ट रूप से बंद (गोपनीयता सुरक्षा)।',
                  ),
                ),
                value: _shareContactNames,
                onChanged: (v) => setState(() => _shareContactNames = v),
              ),
              const Divider(height: 24),
              ListTile(
                leading: const Icon(Icons.home_outlined),
                title: Text(
                  pickLang(
                    lang,
                    en: 'Simple Home Screen',
                    ta: 'எளிய முகப்புத் திரை',
                    hi: 'सरल होम स्क्रीन',
                  ),
                ),
                subtitle: Text(
                  pickLang(
                    lang,
                    en: 'Optional large-icon launcher with Ask Saarthi at the top.',
                    ta: 'மேலே சாரதியுடன் கூடிய பெரிய ஐகான் முகப்புத் திரை.',
                    hi: 'ऊपर सारथी बटन के साथ बड़े आइकन वाली होम स्क्रीन।',
                  ),
                ),
                trailing: TextButton(
                  onPressed: () => SaarthiBridge.openSimpleLauncher(),
                  child: Text(pickLang(lang, en: 'Open', ta: 'திற', hi: 'खोलें')),
                ),
                onTap: () => SaarthiBridge.openDefaultHomeSettings(),
              ),
              const Divider(height: 24),
              Card(
                child: Padding(
                  padding: const EdgeInsets.all(16),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        pickLang(
                          lang,
                          en: 'Live AI Server URL',
                          ta: 'நேரடி AI சர்வர் URL',
                          hi: 'लाइव AI सर्वर URL',
                        ),
                        style: const TextStyle(fontSize: 16, fontWeight: FontWeight.w700),
                      ),
                      const SizedBox(height: 8),
                      TextField(
                        key: const Key('server_url_field'),
                        controller: _serverController,
                        keyboardType: TextInputType.url,
                        decoration: InputDecoration(
                          hintText: 'http://192.168.1.10:8000',
                          border: const OutlineInputBorder(),
                          isDense: true,
                        ),
                      ),
                      const SizedBox(height: 8),
                      Wrap(
                        spacing: 8,
                        runSpacing: 8,
                        crossAxisAlignment: WrapCrossAlignment.center,
                        children: [
                          FilledButton(
                            onPressed: () => _saveServerUrl(lang),
                            child: Text(pickLang(lang, en: 'Save & Test', ta: 'சேமித்து சோதி', hi: 'सहेजें और जाँचें')),
                          ),
                          OutlinedButton(
                            key: const Key('test_connection_button'),
                            onPressed: _testingConnection
                                ? null
                                : () => _runConnectionDiagnostics(lang),
                            child: Text(pickLang(lang, en: 'Test connection', ta: 'இணைப்பைச் சோதி', hi: 'कनेक्शन जाँचें')),
                          ),
                          TextButton(
                            onPressed: () async {
                              _serverController.clear();
                              await SaarthiBackendApi.shared.setCustomBaseUrl(null);
                              if (mounted) {
                                setState(() {
                                  _serverStatus = null;
                                  _diagnostics = null;
                                });
                              }
                            },
                            child: Text(pickLang(lang, en: 'Reset', ta: 'மீட்டமை', hi: 'रीसेट')),
                          ),
                        ],
                      ),
                      if (_serverStatus != null) ...[
                        const SizedBox(height: 6),
                        Text(_serverStatus!, style: const TextStyle(fontSize: 13, fontWeight: FontWeight.w600)),
                      ],
                      if (_diagnostics != null) ...[
                        const SizedBox(height: 8),
                        ..._diagnostics!.candidates.map(
                          (c) => Text(
                            '${c.ok ? "OK" : "FAIL"} ${c.url} (${c.latencyMs}ms${c.statusCode != null ? ", HTTP ${c.statusCode}" : ""}${c.error != null ? ", ${c.error}" : ""})',
                            style: const TextStyle(fontSize: 12),
                          ),
                        ),
                        if (_diagnostics!.readyPayload?['checks'] is Map) ...[
                          const SizedBox(height: 4),
                          Text(
                            '/ready: ${(_diagnostics!.readyPayload!['checks'] as Map).entries.map((e) => '${e.key}=${e.value}').join(', ')}',
                            style: const TextStyle(fontSize: 12),
                          ),
                        ],
                      ],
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
