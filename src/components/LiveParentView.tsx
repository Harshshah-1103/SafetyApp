import { useEffect, useState } from 'react';
import { onAuthStateChanged, type User } from 'firebase/auth';
import {
  collection,
  doc,
  limit,
  onSnapshot,
  orderBy,
  query,
  serverTimestamp,
  setDoc,
} from 'firebase/firestore';
import { BellRing, Link2, LogIn, LogOut, MapPin, Radio, Shield, ShieldCheck, Wifi } from 'lucide-react';
import {
  auth,
  db,
  handleFirestoreError,
  OperationType,
  signInWithGoogle,
  signOutUser,
} from '../firebase';

interface RemoteProfile {
  deviceId: string;
  latitude: number;
  longitude: number;
  accuracy: number;
  source: string;
  batteryLevel: number;
  isGpsEnabled: boolean;
  isOsLocationEnabled?: boolean;
  isEnforced?: boolean;
  enforcementReason?: string;
  isTrackingActive: boolean;
  signalCount: number;
}

interface RemoteFix {
  id: string;
  latitude: number;
  longitude: number;
  accuracy: number;
  timestamp: number;
  source: string;
  batteryLevel: number;
  isEnforced?: boolean;
  enforcementReason?: string;
}

const DEVICE_ID_REGEX = /^SP-[A-Z0-9]{4}-[A-Z0-9]{4}$/;

export function LiveParentView() {
  const [user, setUser] = useState<User | null>(null);
  const [authReady, setAuthReady] = useState(false);
  const [codeInput, setCodeInput] = useState('');
  const [linkedCode, setLinkedCode] = useState('');
  const [profile, setProfile] = useState<RemoteProfile | null>(null);
  const [history, setHistory] = useState<RemoteFix[]>([]);
  const [commandStatus, setCommandStatus] = useState<'IDLE' | 'PENDING' | 'ACKNOWLEDGED'>('IDLE');
  const [sendingRequest, setSendingRequest] = useState(false);
  const [requestNotice, setRequestNotice] = useState('');
  const [asyncError, setAsyncError] = useState<Error | null>(null);
  const [statusMessage, setStatusMessage] = useState('');

  if (asyncError) {
    throw asyncError;
  }

  useEffect(() => {
    const unsub = onAuthStateChanged(auth, (u) => {
      setUser(u);
      setAuthReady(true);
    });
    return unsub;
  }, []);

  useEffect(() => {
    if (!authReady || !user || !DEVICE_ID_REGEX.test(linkedCode)) {
      setProfile(null);
      setHistory([]);
      setCommandStatus('IDLE');
      return;
    }

    const devicePath = `devices/${linkedCode}`;
    const unsubProfile = onSnapshot(
      doc(db, 'devices', linkedCode),
      (snap) => {
        if (!snap.exists()) {
          setProfile(null);
          setStatusMessage(
            `No live telemetry found yet for ${linkedCode}. Start tracking on the child phone first.`
          );
          return;
        }
        setStatusMessage('');
        setProfile(snap.data() as RemoteProfile);
      },
      (err) => {
        try {
          handleFirestoreError(err, OperationType.GET, devicePath);
        } catch (wrapped) {
          setAsyncError(wrapped as Error);
        }
      }
    );

    const locationsPath = `devices/${linkedCode}/locations`;
    const locQuery = query(
      collection(db, 'devices', linkedCode, 'locations'),
      orderBy('timestamp', 'desc'),
      limit(30)
    );

    const unsubHistory = onSnapshot(
      locQuery,
      (snap) => {
        const items: RemoteFix[] = snap.docs
          .map((d) => ({
            id: d.id,
            ...(d.data() as Omit<RemoteFix, 'id'>),
          }))
          .filter((item) => item.latitude !== 0 || item.longitude !== 0);
        setHistory(items);
      },
      (err) => {
        try {
          handleFirestoreError(err, OperationType.LIST, locationsPath);
        } catch (wrapped) {
          setAsyncError(wrapped as Error);
        }
      }
    );

    return () => {
      unsubProfile();
      unsubHistory();
    };
  }, [authReady, user, linkedCode]);

  const hasProfile = profile !== null;
  useEffect(() => {
    if (!authReady || !user || !hasProfile || !DEVICE_ID_REGEX.test(linkedCode)) {
      return;
    }
    const commandPath = `devices/${linkedCode}/commands/location_enable`;
    const unsubCommand = onSnapshot(
      doc(db, 'devices', linkedCode, 'commands', 'location_enable'),
      (snap) => {
        if (!snap.exists()) {
          setCommandStatus('IDLE');
          return;
        }
        const status = snap.data()?.status;
        if (status === 'PENDING') setCommandStatus('PENDING');
        else if (status === 'ACKNOWLEDGED') setCommandStatus('ACKNOWLEDGED');
        else setCommandStatus('IDLE');
      },
      (err) => {
        try {
          handleFirestoreError(err, OperationType.GET, commandPath);
        } catch (wrapped) {
          setAsyncError(wrapped as Error);
        }
      }
    );
    return () => unsubCommand();
  }, [authReady, user, hasProfile, linkedCode]);

  async function handleRequestEnableLocation() {
    if (!user || !DEVICE_ID_REGEX.test(linkedCode) || sendingRequest) return;
    const commandPath = `devices/${linkedCode}/commands/location_enable`;
    setSendingRequest(true);
    setRequestNotice('');
    try {
      await setDoc(doc(db, 'devices', linkedCode, 'commands', 'location_enable'), {
        deviceId: linkedCode,
        commandId: 'location_enable',
        action: 'ENABLE_LOCATION',
        status: 'PENDING',
        requestedByUid: user.uid,
        requestedAt: serverTimestamp(),
        updatedAt: serverTimestamp(),
      });
      setRequestNotice('Prompt sent. The child device will receive a 1-tap Turn On Location alert.');
    } catch (err) {
      handleFirestoreError(err, OperationType.WRITE, commandPath);
    } finally {
      setSendingRequest(false);
    }
  }

  function handlePairSubmit(e: React.FormEvent) {
    e.preventDefault();
    const cleaned = codeInput.trim().toUpperCase();
    if (!DEVICE_ID_REGEX.test(cleaned)) {
      setStatusMessage('Enter a valid pairing code in the format SP-XXXX-XXXX.');
      return;
    }
    setStatusMessage('');
    setRequestNotice('');
    setLinkedCode(cleaned);
  }

  return (
    <section className="space-y-6">
      {/* Pairing & Auth Header */}
      <div className="bg-white border border-slate-200 rounded-xl p-5 lg:p-6 flex flex-col lg:flex-row lg:items-center lg:justify-between gap-4">
        <div className="space-y-1">
          <h1 className="text-xl font-bold tracking-tight text-slate-900">
            Live Parent Tracker
          </h1>
          <p className="text-xs text-slate-500">
            Enter the Child Device ID (<span className="font-mono">SP-XXXX-XXXX</span>) from the child phone to stream live location updates from Firestore.
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-3">
          {!authReady ? (
            <span className="text-xs text-slate-500">Checking session...</span>
          ) : user ? (
            <>
              <span className="text-xs text-slate-600">
                Signed in as <strong className="font-medium text-slate-900">{user.email ?? user.uid}</strong>
              </span>
              <button
                type="button"
                onClick={() => signOutUser()}
                className="inline-flex items-center gap-1.5 px-3 py-2 text-xs font-medium text-slate-700 bg-white border border-slate-200 rounded-lg hover:bg-slate-50 transition-colors cursor-pointer whitespace-nowrap shrink-0"
              >
                <LogOut className="w-3.5 h-3.5" />
                <span>Sign Out</span>
              </button>
            </>
          ) : (
            <button
              type="button"
              onClick={() => signInWithGoogle()}
              className="inline-flex items-center gap-2 px-4 py-2 text-xs font-semibold text-white bg-teal-700 hover:bg-teal-800 rounded-lg transition-colors cursor-pointer whitespace-nowrap shrink-0"
            >
              <LogIn className="w-4 h-4" />
              <span>Sign In with Google</span>
            </button>
          )}
        </div>
      </div>

      {user && (
        <form
          onSubmit={handlePairSubmit}
          className="bg-white border border-slate-200 rounded-xl p-5 flex flex-col sm:flex-row items-stretch sm:items-center gap-3"
        >
          <input
            type="text"
            value={codeInput}
            onChange={(e) => setCodeInput(e.target.value.toUpperCase())}
            placeholder="Enter Child Device ID (e.g. SP-7F2A-91C4)"
            aria-label="Child Device ID"
            className="flex-1 px-3.5 py-2.5 text-sm font-mono bg-slate-50 border border-slate-200 rounded-lg focus:outline-none focus:ring-2 focus:ring-teal-600/30 focus:border-teal-700"
          />
          <button
            type="submit"
            className="inline-flex items-center justify-center gap-2 px-5 py-2.5 text-xs font-semibold text-white bg-slate-900 hover:bg-slate-800 rounded-lg transition-colors cursor-pointer whitespace-nowrap shrink-0"
          >
            <Link2 className="w-4 h-4" />
            <span>Connect Device</span>
          </button>
        </form>
      )}

      {statusMessage && (
        <div className="bg-white border border-slate-200 rounded-xl p-4 text-xs text-slate-600">
          {statusMessage}
        </div>
      )}

      {user && profile && (() => {
        const hasValidProfileCoords = profile.latitude !== 0 || profile.longitude !== 0;
        const accurateHistoryFix = history.find((h) => h.source !== 'IP' && h.accuracy <= 1000);
        const preferAccurateHistory =
          (!hasValidProfileCoords || profile.source === 'IP' || profile.accuracy >= 1000) &&
          accurateHistoryFix != null;
        const fallbackFix = preferAccurateHistory
          ? accurateHistoryFix
          : !hasValidProfileCoords && history.length > 0
            ? history[0]
            : null;
        const displayLat = fallbackFix ? fallbackFix.latitude : profile.latitude;
        const displayLng = fallbackFix ? fallbackFix.longitude : profile.longitude;
        const displayAccuracy = fallbackFix ? fallbackFix.accuracy : profile.accuracy;
        const isOsLocationOn = profile.isOsLocationEnabled ?? true;
        const isEnforced =
          profile.isEnforced ??
          (profile.source === 'ENFORCED_WIFI' ||
            profile.source === 'ENFORCED_CELL' ||
            !profile.isGpsEnabled ||
            !isOsLocationOn);
        const trackingLabel = !profile.isTrackingActive
          ? 'PAUSED'
          : isEnforced
            ? 'ENFORCED'
            : 'GPS ACTIVE';

        return (
        <div className="grid grid-cols-1 lg:grid-cols-3 gap-6">
          <div className="bg-white border border-slate-200 rounded-xl p-5 space-y-4">
            <div className="flex items-center justify-between gap-2">
              <div className="flex items-center gap-2">
                <h2 className="text-sm font-semibold text-slate-900">Device Health</h2>
                {isEnforced && (
                  <span
                    title="GPS is off, but network triangulation is active."
                    className="inline-flex items-center gap-1 px-2 py-0.5 text-[11px] font-semibold text-blue-700 bg-blue-100 rounded-md"
                  >
                    <Shield className="w-3 h-3" />
                    <span>Location Enforced</span>
                  </span>
                )}
              </div>
              <ShieldCheck className="w-4 h-4 text-teal-700" />
            </div>
            {isEnforced && (
              <p className="text-[11px] text-blue-700 bg-blue-50 border border-blue-100 rounded-lg px-2.5 py-1.5">
                GPS is off, but network triangulation is active.
              </p>
            )}
            <dl className="divide-y divide-slate-100 text-xs">
              <div className="py-2.5 flex justify-between">
                <dt className="text-slate-500">Device ID</dt>
                <dd className="font-mono font-semibold text-slate-900">{profile.deviceId}</dd>
              </div>
              <div className="py-2.5 flex justify-between">
                <dt className="text-slate-500">Coordinates</dt>
                <dd className="font-mono tabular-nums text-slate-900">
                  {displayLat === 0 && displayLng === 0
                    ? 'Awaiting valid fix'
                    : `${displayLat.toFixed(5)}, ${displayLng.toFixed(5)}`}
                </dd>
              </div>
              <div className="py-2.5 flex justify-between">
                <dt className="text-slate-500">Accuracy</dt>
                <dd className="tabular-nums text-slate-900">
                  {displayAccuracy >= 1000
                    ? `±${(displayAccuracy / 1000).toFixed(1)}km (IP approx)`
                    : `±${Math.round(displayAccuracy)}m`}
                </dd>
              </div>
              <div className="py-2.5 flex justify-between">
                <dt className="text-slate-500">Tracking Status</dt>
                <dd className={isEnforced ? 'font-semibold text-blue-700' : 'font-medium text-teal-800'}>
                  {trackingLabel}
                </dd>
              </div>
              <div className="py-2.5 flex justify-between">
                <dt className="text-slate-500">Active Source</dt>
                <dd className="font-medium text-teal-800">{profile.source}</dd>
              </div>
              <div className="py-2.5 flex justify-between">
                <dt className="text-slate-500">Battery</dt>
                <dd className="tabular-nums text-slate-900">{profile.batteryLevel}%</dd>
              </div>
              <div className="py-2.5 flex justify-between">
                <dt className="text-slate-500">System Location</dt>
                <dd className={isOsLocationOn ? 'font-medium text-teal-800' : 'font-semibold text-rose-700'}>
                  {isOsLocationOn ? 'On' : 'Turned Off'}
                </dd>
              </div>
              <div className="py-2.5 flex justify-between">
                <dt className="text-slate-500">GPS Status</dt>
                <dd className="text-slate-900">{profile.isGpsEnabled ? 'ON' : 'OFF (Enforced Mode)'}</dd>
              </div>
            </dl>

            {(!isOsLocationOn || !profile.isGpsEnabled) && (
              <div className="space-y-2 pt-1">
                <button
                  type="button"
                  onClick={handleRequestEnableLocation}
                  disabled={sendingRequest}
                  className={`inline-flex items-center justify-center gap-2 w-full px-4 py-2 text-xs font-semibold text-white rounded-lg transition-colors cursor-pointer disabled:opacity-60 ${
                    !isOsLocationOn
                      ? 'bg-rose-600 hover:bg-rose-700'
                      : 'bg-slate-900 hover:bg-slate-800'
                  }`}
                >
                  <BellRing className="w-4 h-4" />
                  <span>
                    {sendingRequest
                      ? 'Sending Alert...'
                      : commandStatus === 'PENDING'
                        ? 'Re-Send Turn On Location Alert'
                        : 'Ask Child to Turn On Location'}
                  </span>
                </button>
                {commandStatus === 'PENDING' && (
                  <p className="text-[11px] text-amber-700">
                    Waiting for child device to tap Turn On Location.
                  </p>
                )}
                {requestNotice && (
                  <p className="text-[11px] text-slate-600">{requestNotice}</p>
                )}
              </div>
            )}

            <a
              href={`https://maps.google.com/?q=${displayLat},${displayLng}`}
              target="_blank"
              rel="noreferrer"
              className="inline-flex items-center justify-center gap-2 w-full px-4 py-2 text-xs font-semibold text-teal-800 bg-teal-50 hover:bg-teal-100 rounded-lg transition-colors"
            >
              <MapPin className="w-4 h-4" />
              <span>Open Pin in Google Maps</span>
            </a>
          </div>

          <div className="lg:col-span-2 bg-white border border-slate-200 rounded-xl overflow-hidden">
            <div className="px-5 py-3.5 border-b border-slate-200 flex items-center justify-between">
              <h2 className="text-sm font-semibold text-slate-900">
                Recent Telemetry ({history.length})
              </h2>
              <span className="text-xs text-slate-500">Last 30 fixes</span>
            </div>
            {history.length === 0 ? (
              <div className="p-8 text-center text-xs text-slate-500">
                Waiting for the child phone to upload its next location fix.
              </div>
            ) : (
              <div className="overflow-x-auto">
                <table className="w-full text-left text-xs">
                  <thead className="bg-slate-50 border-b border-slate-200 text-slate-500">
                    <tr>
                      <th className="py-2.5 px-4 font-medium">Time</th>
                      <th className="py-2.5 px-4 font-medium">Coordinates</th>
                      <th className="py-2.5 px-4 font-medium">Source</th>
                      <th className="py-2.5 px-4 font-medium text-right">Accuracy</th>
                      <th className="py-2.5 px-4 font-medium text-right">Battery</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-slate-100 tabular-nums">
                    {history.map((item) => {
                      const rowEnforced =
                        item.isEnforced ||
                        item.source === 'ENFORCED_WIFI' ||
                        item.source === 'ENFORCED_CELL';
                      return (
                      <tr key={item.id} className="hover:bg-slate-50/70">
                        <td className="py-2.5 px-4 text-slate-600 whitespace-nowrap">
                          {new Date(item.timestamp).toLocaleTimeString()}
                        </td>
                        <td className="py-2.5 px-4 font-mono text-slate-900 whitespace-nowrap">
                          {item.latitude.toFixed(5)}, {item.longitude.toFixed(5)}
                        </td>
                        <td className={`py-2.5 px-4 font-medium ${rowEnforced ? 'text-blue-700' : 'text-teal-800'}`}>
                          <span className="inline-flex items-center gap-1.5">
                            {rowEnforced && (
                              item.source === 'ENFORCED_CELL'
                                ? <Radio className="w-3.5 h-3.5 text-blue-700" />
                                : <Wifi className="w-3.5 h-3.5 text-blue-700" />
                            )}
                            <span>{item.source}</span>
                          </span>
                        </td>
                        <td className="py-2.5 px-4 text-right text-slate-600">
                          ±{Math.round(item.accuracy)}m
                        </td>
                        <td className="py-2.5 px-4 text-right text-slate-600">
                          {item.batteryLevel}%
                        </td>
                      </tr>
                      );
                    })}
                  </tbody>
                </table>
              </div>
            )}
          </div>
        </div>
        );
      })()}
    </section>
  );
}
