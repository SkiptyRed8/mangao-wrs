import 'dart:typed_data';

import 'package:file_picker/file_picker.dart';
import 'package:flutter/foundation.dart' show kIsWeb;
import 'package:flutter/material.dart';
import 'package:url_launcher/url_launcher.dart';

import '../../config.dart';
import '../../services/api.dart';
import '../../services/app_state.dart';
import '../../services/net.dart';
import '../../theme/brand.dart';
import '../../widgets/common.dart';

/// Prices & Settings > Back up data (owner): one spreadsheet with all the station's records (orders,
/// sales, stock, customers, loans, damaged gallons, alerts), to keep outside the online database.
/// Passwords and photos are not included. The owner is reminded once a week.
class BackupScreen extends StatefulWidget {
  const BackupScreen({super.key});

  @override
  State<BackupScreen> createState() => _BackupScreenState();
}

class _BackupScreenState extends State<BackupScreen> {
  final _loader = GlobalKey<LoaderState<Map<String, dynamic>>>();
  ApiException? _error;
  bool _busy = false;
  bool? _saved;

  static const _notSaved = ApiException(0, 'DOWNLOAD', 'Backup not saved', 'Check the internet, then tap Download backup again.');

  Future<void> _make() async {
    setState(() {
      _busy = true;
      _error = null;
      _saved = null;
    });
    try {
      final r = await app.api.post('/api/export', {'report': 'backup'});
      final url = '${AppConfig.apiUrl}${r['url']}';
      final name = r['fileName'] as String;
      if (kIsWeb) {
        // Same tab: the server sends the file as a download, so the page stays.
        final ok = await launchUrl(Uri.parse(url), webOnlyWindowName: '_self');
        if (!ok) throw _notSaved;
        if (mounted) setState(() => _saved = true);
      } else {
        final res = await makeHttpClient().get(Uri.parse(url)).timeout(const Duration(seconds: 90));
        if (res.statusCode != 200 || res.bodyBytes.isEmpty) throw _notSaved;
        final Uint8List bytes = res.bodyBytes;
        final uri = await FilePicker.saveFile(
          fileName: name,
          bytes: bytes,
          mimeType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
          dialogTitle: 'Save backup',
        );
        if (mounted) setState(() => _saved = uri != null);
      }
    } on ApiException catch (e) {
      if (mounted) setState(() => _error = e);
    } catch (_) {
      if (mounted) setState(() => _error = _notSaved);
    }
    if (mounted) setState(() => _busy = false);
    await Future<void>.delayed(const Duration(seconds: 1));
    _loader.currentState?.reload();
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('Back up data')),
      body: Loader<Map<String, dynamic>>(
        key: _loader,
        load: () => app.api.get('/api/export/backup'),
        builder: (context, d, reload) => Body([
          if (_error != null) MsgBanner(_error!.title, sub: _error!.message),
          if (_saved == true) const Note('Backup saved. Keep the file on a laptop or a USB drive.'),
          Box(
            child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
              const Label('Last backup'),
              const Gap(4),
              Text(d['lastBackupText'] as String, style: const TextStyle(fontSize: 17, fontWeight: FontWeight.w800)),
            ]),
          ),
          const Gap(12),
          const Text(
            'The backup is one spreadsheet with all the records: orders, sales, stock, customers, borrowed and '
            'damaged gallons, and alerts. Passwords and photos are not included. Make a backup once a week; '
            'the app reminds you when it has been 7 days.',
            style: TextStyle(color: Brand.muted),
          ),
        ]),
      ),
      bottomNavigationBar: Bottom([Btn('Download backup', _busy ? null : _make, busy: _busy)]),
    );
  }
}
