'use strict';

/**
 * Kleiner Ersatz für node:events – für den Code, den Computer und Browser teilen. Kann on/once/off/emit;
 * 'error' ohne Zuhörer wirft hier nicht (anders als in Node).
 */
class Emitter {
  constructor() {
    this.listeners_ = new Map();
  }

  on(event, fn) {
    if (!this.listeners_.has(event)) this.listeners_.set(event, []);
    this.listeners_.get(event).push(fn);
    return this;
  }

  addListener(event, fn) {
    return this.on(event, fn);
  }

  once(event, fn) {
    const wrapper = (...args) => {
      this.off(event, wrapper);
      fn.apply(this, args);
    };
    wrapper.original = fn;
    return this.on(event, wrapper);
  }

  off(event, fn) {
    const list = this.listeners_.get(event);
    if (!list) return this;
    const i = list.findIndex((l) => l === fn || l.original === fn);
    if (i >= 0) list.splice(i, 1);
    if (!list.length) this.listeners_.delete(event);
    return this;
  }

  removeListener(event, fn) {
    return this.off(event, fn);
  }

  removeAllListeners(event) {
    if (event === undefined) this.listeners_.clear();
    else this.listeners_.delete(event);
    return this;
  }

  listenerCount(event) {
    return this.listeners_.get(event)?.length || 0;
  }

  emit(event, ...args) {
    const list = this.listeners_.get(event);
    if (!list) return false;
    for (const fn of [...list]) fn.apply(this, args);
    return true;
  }
}

module.exports = { Emitter };
