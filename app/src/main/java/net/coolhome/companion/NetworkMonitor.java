package net.coolhome.companion;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import java.util.Objects;

/**
 * Observes validated Internet access on Android's default network. This is route availability, not
 * proof that the cloud or any AC is online. Listener callbacks run on the start caller or a
 * ConnectivityManager callback thread; the owner must marshal updates and guard its own
 * lifecycle/session generation. Requires the normal ACCESS_NETWORK_STATE manifest permission.
 */
public final class NetworkMonitor implements AutoCloseable {
  public interface Listener {
    void onNetwork(boolean available);

    /** A different working network took over (e.g. Wi-Fi to mobile); sockets on the old one die. */
    default void onSwitched() {}
  }

  private final ConnectivityManager manager;
  private final Listener listener;
  private final Object lock = new Object(), notificationLock = new Object();
  private ConnectivityManager.NetworkCallback callback;
  private Network current, lastValidated;
  private boolean started, registered;
  private Boolean lastAvailable;
  private long generation, stateVersion;

  public NetworkMonitor(Context context, Listener listener) {
    Objects.requireNonNull(context, "Context required");
    this.listener = Objects.requireNonNull(listener, "Listener required");
    Context app = context.getApplicationContext();
    if (app == null) app = context;
    manager = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
  }

  /** Idempotent. Publishes one initial snapshot, including false when no validated route exists. */
  public void start() {
    final long epoch, initialVersion;
    final boolean initial;
    synchronized (lock) {
      if (started) return;
      started = true;
      registered = false;
      lastAvailable = null;
      stateVersion = 0;
      epoch = ++generation;
      callback =
          new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
              synchronized (lock) {
                if (!active(epoch) || network.equals(current)) return;
                current = network;
              }
              // Validation comes from onCapabilitiesChanged. A new default network is not reported
              // as "offline" in between: during a Wi-Fi/mobile handover the phone is still online.
            }

            @Override
            public void onCapabilitiesChanged(Network network, NetworkCapabilities capabilities) {
              final long version;
              final boolean ok = validated(capabilities);
              boolean switched = false;
              synchronized (lock) {
                if (!active(epoch) || !network.equals(current)) return;
                version = ++stateVersion;
                if (ok) {
                  switched = lastValidated != null && !network.equals(lastValidated);
                  lastValidated = network;
                }
              }
              publish(epoch, version, ok);
              if (switched)
                synchronized (notificationLock) {
                  if (active(epoch)) listener.onSwitched();
                }
            }

            @Override
            public void onLost(Network network) {
              final long version;
              synchronized (lock) {
                if (!active(epoch) || !network.equals(current)) return;
                current = null;
                version = ++stateVersion;
              }
              publish(epoch, version, false);
            }

            @Override
            public void onUnavailable() {
              final long version;
              synchronized (lock) {
                if (!active(epoch)) return;
                current = null;
                version = ++stateVersion;
              }
              publish(epoch, version, false);
            }
          };
      boolean available = manager == null;
      if (manager != null) {
        try {
          manager.registerDefaultNetworkCallback(callback);
          registered = true;
          current = manager.getActiveNetwork();
          available = current != null && validated(manager.getNetworkCapabilities(current));
          if (available) lastValidated = current;
        } catch (SecurityException | IllegalArgumentException e) {
          // No route information: assume online and let the connection itself find out, rather
          // than blocking the app forever.
          current = null;
          available = true;
        }
      }
      initial = available;
      initialVersion = stateVersion;
    }
    publish(epoch, initialVersion, initial);
  }

  private static boolean validated(NetworkCapabilities capabilities) {
    return capabilities != null
        && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
  }

  private boolean active(long epoch) {
    return started && generation == epoch;
  }

  private void publish(long epoch, long version, boolean available) {
    synchronized (notificationLock) {
      synchronized (lock) {
        if (!active(epoch)
            || stateVersion != version
            || lastAvailable != null && lastAvailable == available) return;
        lastAvailable = available;
      }
      listener.onNetwork(available);
    }
  }

  /** Unregisters exactly the callback owned by this monitor. May be called repeatedly. */
  @Override
  public void close() {
    synchronized (lock) {
      if (!started) return;
      started = false;
      generation++;
      current = null;
      lastAvailable = null;
      if (registered && manager != null && callback != null) {
        try {
          manager.unregisterNetworkCallback(callback);
        } catch (IllegalArgumentException | SecurityException ignored) {
          /* Already removed by the platform. */
        }
      }
      registered = false;
      callback = null;
    }
  }
}
