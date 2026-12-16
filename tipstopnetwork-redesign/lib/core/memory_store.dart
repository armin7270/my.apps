import 'dart:async';
import 'dart:convert';

import 'orchestrator.dart';

/// Last-healthy-connection memory, keyed by network fingerprint + lock.
///
/// The orchestrator's synchronous [ConnectionMemory] stays the in-race
/// view; this store is the durable layer behind it. Persistence is by
/// injection: the platform layer supplies a [KeyValueStorage] (file,
/// SharedPreferences, ...) and nothing here touches disk by itself.
library;

class RememberedConnection {
  const RememberedConnection({
    required this.engine,
    this.exitCountry,
    this.exitIp,
    this.selected,
    this.updatedAt,
  });

  final String engine;
  final String? exitCountry;
  final String? exitIp;

  /// Last healthy selected candidate (peer/config), for instant reconnect.
  final String? selected;
  final DateTime? updatedAt;

  Map<String, dynamic> toJson() => {
        'engine': engine,
        'exitCountry': exitCountry,
        'exitIp': exitIp,
        'selected': selected,
        'updatedAt': updatedAt?.toIso8601String(),
      };

  static RememberedConnection? fromJson(dynamic raw) {
    if (raw is! Map || raw['engine'] == null) return null;
    return RememberedConnection(
      engine: raw['engine'].toString(),
      exitCountry: raw['exitCountry']?.toString(),
      exitIp: raw['exitIp']?.toString(),
      selected: raw['selected']?.toString(),
      updatedAt: DateTime.tryParse(raw['updatedAt']?.toString() ?? ''),
    );
  }
}

abstract class MemoryStore {
  Future<RememberedConnection?> lookup(String networkFp, String? lock);
  Future<void> store(String networkFp, String? lock, RememberedConnection c);
  Future<void> clear(String networkFp, String? lock);
}

String memoryKey(String networkFp, String? lock) =>
    'tipstopnetwork.memory.$networkFp|${lock ?? ''}';

/// In-memory implementation; also the fallback when no storage is injected.
class InMemoryMemoryStore implements MemoryStore {
  final Map<String, RememberedConnection> _entries = {};

  @override
  Future<RememberedConnection?> lookup(String networkFp, String? lock) async =>
      _entries[memoryKey(networkFp, lock)];

  @override
  Future<void> store(
      String networkFp, String? lock, RememberedConnection c) async {
    _entries[memoryKey(networkFp, lock)] = c;
  }

  @override
  Future<void> clear(String networkFp, String? lock) async {
    _entries.remove(memoryKey(networkFp, lock));
  }
}

/// Minimal string key/value storage injected by the platform layer.
abstract class KeyValueStorage {
  Future<String?> read(String key);
  Future<void> write(String key, String value);
  Future<void> delete(String key);
}

/// Durable store over injected [KeyValueStorage], JSON-encoded.
/// Corrupt/unreadable entries read back as null (no memory) rather than
/// crashing a connect; they are overwritten on the next healthy store.
class PersistentMemoryStore implements MemoryStore {
  PersistentMemoryStore(this.storage);
  final KeyValueStorage storage;

  @override
  Future<RememberedConnection?> lookup(String networkFp, String? lock) async {
    final raw = await storage.read(memoryKey(networkFp, lock));
    if (raw == null) return null;
    try {
      return RememberedConnection.fromJson(jsonDecode(raw));
    } on FormatException {
      return null;
    }
  }

  @override
  Future<void> store(
      String networkFp, String? lock, RememberedConnection c) {
    return storage.write(memoryKey(networkFp, lock), jsonEncode(c.toJson()));
  }

  @override
  Future<void> clear(String networkFp, String? lock) =>
      storage.delete(memoryKey(networkFp, lock));
}

/// [ConnectionMemory] mirrored to a [MemoryStore]: [hydrate] loads the
/// durable entry before a connect (so a network-decided engine whose exit
/// on this network is already known can be pre-rejected, and the healthy
/// engine is ordered first), and every [store] persists in the background.
/// Remembered data only orders/pre-rejects — the orchestrator still races
/// and re-proves; nothing here is trusted blind.
class SyncedConnectionMemory extends ConnectionMemory {
  SyncedConnectionMemory(this.store);
  final MemoryStore store;

  Future<void> hydrate(String networkFp, String? lock) async {
    final remembered = await store.lookup(networkFp, lock);
    if (remembered == null) return;
    super.store(networkFp, lock,
        engine: remembered.engine,
        exitCountry: remembered.exitCountry,
        exitIp: remembered.exitIp);
  }

  @override
  void store(String networkFp, String? lock,
      {required String engine, String? exitCountry, String? exitIp}) {
    super.store(networkFp, lock,
        engine: engine, exitCountry: exitCountry, exitIp: exitIp);
    unawaited(store
        .store(
            networkFp,
            lock,
            RememberedConnection(
              engine: engine,
              exitCountry: exitCountry,
              exitIp: exitIp,
              updatedAt: DateTime.now(),
            ))
        .catchError((Object _) {}));
  }
}

void unawaited(Future<void> future) {}
