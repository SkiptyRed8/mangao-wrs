import 'package:flutter/material.dart';

import '../../services/api.dart';
import '../../services/app_state.dart';
import '../../theme/brand.dart';
import '../../utils/request_id.dart';
import '../../widgets/common.dart';

/// Rate & Review (customers and guests): stars for the app and for the station's service (water and
/// delivery), an optional review of the app, and optional feedback for the station. Opened from
/// My Account > Rate the app, or from a delivered order (Order Details > Rate your experience).
/// Returns true after it is sent.
class FeedbackScreen extends StatefulWidget {
  final int? orderId;
  const FeedbackScreen({super.key, this.orderId});

  @override
  State<FeedbackScreen> createState() => _FeedbackScreenState();
}

class _FeedbackScreenState extends State<FeedbackScreen> {
  int _app = 0;
  int _service = 0;
  final _appReview = TextEditingController();
  final _serviceFeedback = TextEditingController();
  final _requestId = newRequestId();
  ApiException? _error;
  bool _busy = false;

  @override
  void dispose() {
    _appReview.dispose();
    _serviceFeedback.dispose();
    super.dispose();
  }

  Future<void> _send() async {
    FocusScope.of(context).unfocus();
    if (_app == 0 || _service == 0) {
      setState(() => _error = _app == 0
          ? const ApiException(400, 'APP_RATING_MISSING', 'Rate the app', 'Tap 1 to 5 stars for the app.')
          : const ApiException(400, 'SERVICE_RATING_MISSING', 'Rate our service', 'Tap 1 to 5 stars for the station\'s service.'));
      return;
    }
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      final r = await app.api.post('/api/feedback', {
        'appRating': _app,
        'appReview': _appReview.text,
        'serviceRating': _service,
        'serviceFeedback': _serviceFeedback.text,
        if (widget.orderId != null) 'orderId': widget.orderId,
        'requestId': _requestId,
      });
      if (!mounted) return;
      toast(context, (r['message'] ?? 'Thank you for your feedback!') as String);
      Navigator.pop(context, true);
    } on ApiException catch (e) {
      if (mounted) {
        setState(() {
          _error = e;
          _busy = false;
        });
      }
    }
  }

  Widget _stars(int value, ValueChanged<int> onTap, {required bool missing}) => ErrorWrap(
        missing,
        Row(mainAxisAlignment: MainAxisAlignment.center, children: [
          for (var i = 1; i <= 5; i++)
            IconButton(
              iconSize: 38,
              tooltip: '$i of 5',
              onPressed: () => setState(() {
                onTap(i);
                if (_error?.code == 'APP_RATING_MISSING' || _error?.code == 'SERVICE_RATING_MISSING') _error = null;
              }),
              icon: Icon(i <= value ? Icons.star_rounded : Icons.star_outline_rounded, color: i <= value ? const Color(0xFFF5B301) : Brand.muted),
            ),
        ]),
      );

  static const _words = ['', 'Poor', 'Fair', 'Good', 'Very good', 'Excellent'];

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: Text(widget.orderId == null ? 'Rate the app' : 'Rate your experience')),
      body: Body([
        if (_error != null) MsgBanner(_error!.title, sub: _error!.message),
        if (widget.orderId != null) Text('Order #${widget.orderId}', style: const TextStyle(color: Brand.muted)),
        const Label('How easy is the app to use?'),
        _stars(_app, (v) => _app = v, missing: _error?.code == 'APP_RATING_MISSING'),
        Center(child: Text(_words[_app], style: const TextStyle(color: Brand.muted))),
        const Gap(6),
        Field('Review of the app (optional)', _appReview, hint: 'What do you like? What should we improve?', lines: 3),
        const Gap(12),
        const Label('How was our water and delivery?'),
        _stars(_service, (v) => _service = v, missing: _error?.code == 'SERVICE_RATING_MISSING'),
        Center(child: Text(_words[_service], style: const TextStyle(color: Brand.muted))),
        const Gap(6),
        Field('Feedback for the station (optional)', _serviceFeedback, hint: 'The water, the rider, the delivery time...', lines: 3),
      ]),
      bottomNavigationBar: Bottom([Btn('Send feedback', _busy ? null : _send, busy: _busy)]),
    );
  }
}
