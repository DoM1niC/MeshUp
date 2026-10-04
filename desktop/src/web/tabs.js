'use strict';

/**
 * Nur ein Tab hält die Verbindung: Der Mesh-Node kennt je Schlüssel genau eine Steuerverbindung, und das Handy
 * spricht mit genau einer Gegenstelle. Wer die Sperre (Web Locks: „meshup-web“) hat, verbindet sich; ein zweiter
 * Tab zeigt „In einem anderen Tab geöffnet – hier verwenden?“. „Hier verwenden“ bittet den anderen Tab über
 * einen BroadcastChannel, loszulassen; der zeigt dann denselben Hinweis.
 */
const LOCK = 'meshup-web';
const CHANNEL = 'meshup-web';

class TabLock {
  constructor({ locks = globalThis.navigator?.locks, BroadcastChannelImpl = globalThis.BroadcastChannel } = {}) {
    this.locks = locks;
    this.channel = BroadcastChannelImpl ? new BroadcastChannelImpl(CHANNEL) : null;
    this.release = null;
    /** Wird aufgerufen, wenn ein anderer Tab übernimmt (vor dem Loslassen). */
    this.onTakenOver = null;
    this.channel?.addEventListener('message', (e) => {
      if (e.data?.t === 'takeover' && this.release) {
        const release = this.release;
        this.release = null;
        Promise.resolve(this.onTakenOver?.()).finally(release);
      }
    });
  }

  get held() {
    return !!this.release;
  }

  /** Sperre nehmen, wenn frei; true = genommen. Ohne Web Locks (alter Browser) gilt jeder Tab als allein. */
  async tryAcquire() {
    if (!this.locks) return true;
    return this.request({ ifAvailable: true });
  }

  /** Den anderen Tab bitten loszulassen und warten, bis die Sperre frei ist. */
  async takeOver() {
    if (!this.locks) return true;
    this.channel?.postMessage({ t: 'takeover' });
    return this.request({});
  }

  request(options) {
    return new Promise((resolve, reject) => {
      this.locks
        .request(LOCK, options, (lock) => {
          if (!lock) {
            resolve(false);
            return null;
          }
          resolve(true);
          // Gehalten, bis release() – solange die Seite offen ist.
          return new Promise((done) => {
            this.release = done;
          });
        })
        .catch(reject);
    });
  }

  /** Freiwillig loslassen (Abmelden). */
  drop() {
    const release = this.release;
    this.release = null;
    release?.();
  }
}

module.exports = { TabLock };
