import 'package:flutter_test/flutter_test.dart';
import 'package:saarthi/core/backend_api.dart';

void main() {
  test('release mode excludes localhost candidates when env URL is empty', () {
    expect(
      SaarthiBackendApi.baseCandidatesFor(releaseMode: true, envUrl: ''),
      isEmpty,
    );
    expect(
      SaarthiBackendApi.baseCandidatesFor(
        releaseMode: true,
        envUrl: 'https://api.saarthi.ai',
      ),
      equals(['https://api.saarthi.ai']),
    );
  });

  test('debug mode falls back to emulator and localhost candidates', () {
    expect(
      SaarthiBackendApi.baseCandidatesFor(releaseMode: false, envUrl: ''),
      equals(['http://10.0.2.2:8000', 'http://localhost:8000']),
    );
  });
}
