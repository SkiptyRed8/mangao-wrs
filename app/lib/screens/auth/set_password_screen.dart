import 'package:flutter/material.dart';

import '../../services/api.dart';
import '../../services/app_state.dart';
import '../../theme/brand.dart';
import '../../widgets/common.dart';

/// First log in with a password from the owner (new staff or rider account, or a reset password):
/// the person sets their own password before using the app. Nobody else then knows it.
class SetPasswordScreen extends StatefulWidget {
  const SetPasswordScreen({super.key});

  @override
  State<SetPasswordScreen> createState() => _SetPasswordScreenState();
}

class _SetPasswordScreenState extends State<SetPasswordScreen> {
  final _old = TextEditingController();
  final _next = TextEditingController();
  final _confirm = TextEditingController();
  ApiException? _error;
  Set<String> _bad = {};
  bool _busy = false;

  @override
  void dispose() {
    for (final c in [_old, _next, _confirm]) {
      c.dispose();
    }
    super.dispose();
  }

  Future<void> _save() async {
    FocusScope.of(context).unfocus();
    final bad = <String>{
      if (_old.text.isEmpty) 'old',
      if (_next.text.length < 6) 'new',
      if (_confirm.text != _next.text) 'confirm',
    };
    if (bad.isNotEmpty) {
      setState(() {
        _bad = bad;
        _error = bad.contains('old')
            ? const ApiException(400, 'OLD_MISSING', 'Temporary password missing', 'Type the password the owner gave you.')
            : bad.contains('new')
                ? const ApiException(400, 'NEW_SHORT', 'New password too short', 'Use at least 6 characters.')
                : const ApiException(400, 'CONFIRM_WRONG', 'Passwords do not match', 'Type the new password again.');
      });
      return;
    }
    setState(() {
      _busy = true;
      _error = null;
      _bad = {};
    });
    try {
      await app.api.post('/api/account/password', {'oldPassword': _old.text, 'newPassword': _next.text});
      final u = app.user;
      if (u != null) await app.setUser(u.passwordChanged());
      if (mounted) toast(context, 'Password changed');
    } on ApiException catch (e) {
      if (!mounted) return;
      setState(() {
        _error = e;
        _busy = false;
        final f = e.data['field'];
        if (f is String) _bad = {f};
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    final name = app.user?.name.split(' ').first ?? '';
    return Scaffold(
      appBar: AppBar(automaticallyImplyLeading: false, title: const Text('Set a new password')),
      body: Body([
        if (_error != null) MsgBanner(_error!.title, sub: _error!.message),
        Text('Welcome, $name!', style: const TextStyle(fontSize: 18, fontWeight: FontWeight.w800)),
        const Gap(4),
        const Text('Your password was given by the owner. Choose your own password to continue.',
            style: TextStyle(color: Brand.muted)),
        const Gap(14),
        ErrorWrap(_bad.contains('old'), Field('Temporary password', _old, hint: 'From the owner', kind: FieldKind.password)),
        ErrorWrap(_bad.contains('new'),
            Field('New password', _next, hint: 'Enter new password', kind: FieldKind.password, helper: 'At least 6 characters.')),
        ErrorWrap(_bad.contains('confirm'), Field('Confirm new password', _confirm, hint: 'Type it again', kind: FieldKind.password)),
      ]),
      bottomNavigationBar: Bottom([
        Btn('Save password', _save, busy: _busy),
        const Gap(8),
        Btn('Log out', _busy ? null : () => app.logout(), outline: true),
      ]),
    );
  }
}
