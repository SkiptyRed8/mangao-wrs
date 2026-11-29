import 'package:flutter/material.dart';

import '../../services/app_state.dart';
import '../../theme/brand.dart';
import '../../widgets/common.dart';
import 'admin_order_details.dart';

/// More > Customer Feedback (owner): the average app and service ratings, how many of each star, and
/// every review, newest first. Tapping a review of an order opens that order.
class FeedbackListScreen extends StatelessWidget {
  const FeedbackListScreen({super.key});

  static Widget _stars(num? n, {double size = 16}) => Row(mainAxisSize: MainAxisSize.min, children: [
        for (var i = 1; i <= 5; i++)
          Icon(n != null && i <= n.round() ? Icons.star_rounded : Icons.star_outline_rounded,
              size: size, color: n != null && i <= n.round() ? const Color(0xFFF5B301) : Brand.muted),
      ]);

  Widget _average(String title, num? avg, List counts, int total) => Expanded(
        child: Box(
          child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            Label(title),
            const Gap(4),
            Text(avg == null ? '-' : avg.toStringAsFixed(1), style: const TextStyle(fontSize: 26, fontWeight: FontWeight.w800)),
            _stars(avg),
            const Gap(6),
            for (var s = 5; s >= 1; s--)
              Row(children: [
                SizedBox(width: 14, child: Text('$s', style: const TextStyle(fontSize: 12, color: Brand.muted))),
                const Icon(Icons.star_rounded, size: 12, color: Color(0xFFF5B301)),
                const SizedBox(width: 4),
                Expanded(
                  child: LinearProgressIndicator(
                    value: total == 0 ? 0 : (counts[s - 1] as num) / total,
                    minHeight: 6,
                    backgroundColor: Brand.light,
                    color: Brand.blue,
                  ),
                ),
                SizedBox(width: 24, child: Text(' ${counts[s - 1]}', style: const TextStyle(fontSize: 12, color: Brand.muted))),
              ]),
          ]),
        ),
      );

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('Customer Feedback')),
      body: Loader<Map<String, dynamic>>(
        load: () => app.api.get('/api/feedback'),
        builder: (context, d, reload) {
          final s = d['summary'] as Map<String, dynamic>;
          final total = (s['count'] as num).toInt();
          final items = [for (final x in d['items'] as List) x as Map<String, dynamic>];
          return Body([
            Text(total == 1 ? '1 review' : '$total reviews', style: const TextStyle(color: Brand.muted)),
            const Gap(8),
            Row(children: [
              _average('The app', s['appAverage'] as num?, s['appStars'] as List, total),
              const SizedBox(width: 10),
              _average('Our service', s['serviceAverage'] as num?, s['serviceStars'] as List, total),
            ]),
            const Gap(12),
            if (items.isEmpty) const Empty('No feedback yet'),
            for (final f in items)
              Padding(
                padding: const EdgeInsets.only(bottom: 8),
                child: Box(
                  onTap: f['orderId'] == null ? null : () => go(context, AdminOrderDetails(orderId: (f['orderId'] as num).toInt())),
                  child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                    Row(children: [
                      Expanded(child: Text((f['name'] ?? 'Guest') as String, style: const TextStyle(fontWeight: FontWeight.w800))),
                      Text(_when(f['at'] as String?), style: const TextStyle(color: Brand.muted, fontSize: 12)),
                    ]),
                    if (f['orderId'] != null) Text('Order #${f['orderId']}', style: const TextStyle(color: Brand.muted, fontSize: 12)),
                    const Gap(6),
                    Row(children: [const SizedBox(width: 70, child: Text('App', style: TextStyle(fontSize: 13))), _stars(f['appRating'] as num?)]),
                    if ((f['appReview'] ?? '').toString().isNotEmpty) Text(f['appReview'] as String, style: const TextStyle(fontSize: 13)),
                    const Gap(4),
                    Row(children: [const SizedBox(width: 70, child: Text('Service', style: TextStyle(fontSize: 13))), _stars(f['serviceRating'] as num?)]),
                    if ((f['serviceFeedback'] ?? '').toString().isNotEmpty) Text(f['serviceFeedback'] as String, style: const TextStyle(fontSize: 13)),
                  ]),
                ),
              ),
          ]);
        },
      ),
    );
  }

  static String _when(String? iso) {
    if (iso == null) return '';
    final t = DateTime.tryParse(iso);
    if (t == null) return '';
    final l = t.toLocal();
    const m = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
    final h = l.hour % 12 == 0 ? 12 : l.hour % 12;
    return '${m[l.month - 1]} ${l.day}, $h:${l.minute.toString().padLeft(2, '0')} ${l.hour < 12 ? 'AM' : 'PM'}';
  }
}
