import 'package:flutter/material.dart';

import '../../core/app_language.dart';

/// History screen (P4) — displays task outcomes only, never transcripts (G4).
/// Displays ONLY ONE active language (English / Tamil / Hindi) at a time.
class HistoryScreen extends StatelessWidget {
  const HistoryScreen({super.key, this.outcomes = const []});

  final List<TaskOutcomeItem> outcomes;

  @override
  Widget build(BuildContext context) {
    return ValueListenableBuilder<AppLanguage>(
      valueListenable: appLanguage,
      builder: (context, lang, _) {
        return Scaffold(
          appBar: AppBar(
            title: Text(pickLang(lang, en: 'History', ta: 'வரலாறு', hi: 'इतिहास')),
          ),
          body: outcomes.isEmpty
              ? Center(
                  child: Text(
                    pickLang(
                      lang,
                      en: 'No completed tasks yet.\nTranscripts are never saved.',
                      ta: 'முடிந்த பணிகள் இல்லை.\nஉரையாடல்கள் சேமிக்கப்படுவதில்லை.',
                      hi: 'अभी कोई कार्य पूरा नहीं हुआ।\nबातचीत कभी सेव नहीं की जाती।',
                    ),
                    textAlign: TextAlign.center,
                    style: const TextStyle(fontSize: 18),
                  ),
                )
              : ListView.builder(
                  itemCount: outcomes.length,
                  itemBuilder: (context, index) {
                    final item = outcomes[index];
                    return ListTile(
                      leading: Icon(
                        item.completed ? Icons.check_circle : Icons.pause_circle,
                        color: item.completed ? Colors.green : Colors.orange,
                      ),
                      title: Text(item.taskLabel),
                      subtitle: Text('${item.appName} • ${item.outcome}'),
                    );
                  },
                ),
        );
      },
    );
  }
}

class TaskOutcomeItem {
  const TaskOutcomeItem({
    required this.taskLabel,
    required this.appName,
    required this.outcome,
    required this.completed,
  });

  final String taskLabel;
  final String appName;
  final String outcome;
  final bool completed;
}
