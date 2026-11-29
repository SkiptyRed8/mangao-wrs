import 'dart:math';

final _rnd = Random.secure();

/// A random code sent with each order form. If the same form reaches the server twice (double tap,
/// slow internet), the server saves the order only once.
String newRequestId() => List.generate(24, (_) => _rnd.nextInt(16).toRadixString(16)).join();
