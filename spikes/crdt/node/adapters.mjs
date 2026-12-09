// One tiny adapter per library so the cross-platform proof and the Wasm benchmark are the same code.
import { LoroDoc } from 'loro-crdt';
import * as A from '@automerge/automerge';
import * as Y from 'yjs';
import * as YW from 'ywasm';

export const adapters = {
  loro: () => {
    let doc = new LoroDoc();
    const cfg = () => doc.configTextStyle({
      bold: { expand: 'after' }, italic: { expand: 'after' }, underline: { expand: 'after' }, strike: { expand: 'after' },
      color: { expand: 'after' }, highlight: { expand: 'after' }, size: { expand: 'after' }, link: { expand: 'none' } });
    cfg();
    const t = () => doc.getText('t');
    return {
      load(b) { doc = new LoroDoc(); cfg(); doc.import(b); },
      apply(b) { doc.import(b); },
      text: () => t().toString(),
      runs: () => t().toDelta().length,
      insert(p, s) { t().insert(p, s); doc.commit(); },
      mark(s, e, k, v) { t().mark({ start: s, end: e }, k, v); doc.commit(); },
      ver: () => doc.oplogVersion(),
      since: (v) => doc.export({ mode: 'update', from: v }),
      snapshot: () => doc.export({ mode: 'snapshot' }),
      len: () => t().length,
    };
  },
  yjs: () => {
    let doc = new Y.Doc();
    const t = () => doc.getText('t');
    return {
      load(b) { doc = new Y.Doc(); Y.applyUpdate(doc, b); },
      apply(b) { Y.applyUpdate(doc, b); },
      text: () => t().toString(),
      runs: () => t().toDelta().length,
      insert(p, s) { t().insert(p, s); },
      mark(s, e, k, v) { t().format(s, e - s, { [k]: v }); },
      ver: () => Y.encodeStateVector(doc),
      since: (v) => Y.encodeStateAsUpdate(doc, v),
      snapshot: () => Y.encodeStateAsUpdate(doc),
      len: () => t().length,
    };
  },
  ywasm: () => {
    let doc = new YW.YDoc();
    const t = () => doc.getText('t');
    return {
      load(b) { doc = new YW.YDoc(); YW.applyUpdate(doc, b, null); },
      apply(b) { YW.applyUpdate(doc, b, null); },
      text: () => t().toString(undefined),
      runs: () => t().toDelta(undefined, undefined, null, undefined).length,
      insert(p, s) { t().insert(p, s, undefined, undefined); },
      mark(s, e, k, v) { t().format(s, e - s, { [k]: v }, undefined); },
      ver: () => YW.encodeStateVector(doc),
      since: (v) => YW.encodeStateAsUpdate(doc, v),
      snapshot: () => YW.encodeStateAsUpdate(doc, null),
      len: () => t().length(undefined),
    };
  },
  automerge: () => {
    let doc = A.init();
    return {
      load(b) { doc = A.load(b); },
      apply(b) { doc = A.loadIncremental(doc, b); },
      text: () => doc.t,
      runs: () => A.spans(doc, ['t']).length,
      insert(p, s) { doc = A.change(doc, (d) => A.splice(d, ['t'], p, 0, s)); },
      mark(s, e, k, v) { doc = A.change(doc, (d) => A.mark(d, ['t'], { start: s, end: e, expand: k === 'link' ? 'none' : 'after' }, k, v)); },
      ver: () => A.getHeads(doc),
      since: (v) => A.saveSince(doc, v),
      snapshot: () => A.save(doc),
      len: () => doc.t.length,
    };
  },
};
