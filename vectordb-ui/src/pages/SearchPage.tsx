import { useState } from "react";
import type { FormEvent } from "react";
import type { Fusion, Hit, SearchMode, SearchRequest } from "../api/types";
import { ErrorBox, JsonView, NeedCollection, Section, useAction } from "../components/common";
import { parseJsonObject, parseVector } from "../lib/vector";
import type { PageProps } from "./PageProps";

/** The inputs that each mode uses (ADR-0009). A new mode adds one entry. */
const MODES: Record<SearchMode, { vector: boolean; text: boolean; fusion: boolean; help: string }> = {
  vector: { vector: true, text: false, fusion: false, help: "Nearest vectors to a pasted vector." },
  keyword: { vector: false, text: true, fusion: false, help: "BM25 over the text field." },
  hybrid: { vector: true, text: true, fusion: true, help: "Vector and keyword results, fused with weighted RRF." },
};
const MODE_NAMES = Object.keys(MODES) as SearchMode[];

const FUSION_FIELDS: { key: keyof Fusion; label: string; step: string }[] = [
  { key: "rrfK", label: "RRF k", step: "1" },
  { key: "candidateK", label: "Candidates", step: "1" },
  { key: "vectorWeight", label: "Vector weight", step: "0.1" },
  { key: "keywordWeight", label: "Keyword weight", step: "0.1" },
];

export function SearchPage({ client, collection, info, openRecord }: PageProps) {
  const [mode, setMode] = useState<SearchMode>("keyword");
  const [text, setText] = useState("");
  const [vector, setVector] = useState("");
  const [k, setK] = useState("10");
  const [filter, setFilter] = useState("");
  const [fusion, setFusion] = useState<Record<string, string>>({});
  const [hits, setHits] = useState<Hit[] | null>(null);
  const [millis, setMillis] = useState(0);
  const action = useAction();

  if (!collection) {
    return <NeedCollection />;
  }
  const name = collection.name;
  const dim = collection.dim;
  const inputs = MODES[mode];
  const maxK = info?.vectordb?.limits.maxK ?? 1000;

  function request(searchMode: SearchMode, vectorValues?: number[]): SearchRequest {
    const used = MODES[searchMode];
    const r: SearchRequest = { mode: searchMode, k: Number(k) };
    if (used.vector) {
      r.vector = vectorValues ?? parseVector(vector, dim);
    }
    if (used.text) {
      if (!text.trim()) {
        throw new Error("enter the text to search for");
      }
      r.text = text;
    }
    const f = parseJsonObject(filter, "the filter");
    if (f) {
      r.filter = f;
    }
    if (used.fusion) {
      const settings: Fusion = {};
      for (const field of FUSION_FIELDS) {
        const v = fusion[field.key];
        if (v) {
          settings[field.key] = Number(v);
        }
      }
      if (Object.keys(settings).length > 0) {
        r.fusion = settings;
      }
    }
    return r;
  }

  async function run(build: () => Promise<SearchRequest> | SearchRequest) {
    const start = performance.now();
    const result = await action.run(async () => client.search(name, await build()));
    if (result) {
      setHits(result);
      setMillis(performance.now() - start);
    }
  }

  function submit(e: FormEvent) {
    e.preventDefault();
    void run(() => request(mode));
  }

  /** "More like this": a vector search with the stored vector of a result. */
  function moreLikeThis(id: string) {
    void run(async () => {
      const record = await client.record(name, id);
      setMode("vector");
      setVector(JSON.stringify(record.vector));
      return request("vector", record.vector);
    });
  }

  return (
    <>
      <Section title={`Search ${name}`}>
        <form onSubmit={submit} className="stack">
          <div className="row" role="radiogroup" aria-label="Mode">
            {MODE_NAMES.map((m) => (
              <label key={m} className="radio">
                <input type="radio" name="mode" checked={mode === m} onChange={() => setMode(m)} />
                {m}
              </label>
            ))}
            <span className="muted">{inputs.help}</span>
          </div>
          {inputs.text && (
            <label>
              Text
              <input value={text} onChange={(e) => setText(e.target.value)} placeholder="red apple" />
            </label>
          )}
          {inputs.vector && (
            <label>
              Vector ({dim} numbers, or use “More like this” on a result)
              <textarea rows={3} value={vector} onChange={(e) => setVector(e.target.value)} placeholder="[0.12, -0.03, …]" />
            </label>
          )}
          <label>
            Filter (JSON, optional)
            <textarea
              rows={2}
              value={filter}
              onChange={(e) => setFilter(e.target.value)}
              placeholder='{"year": {"$gte": 2020}, "lang": {"$in": ["en", "de"]}}'
            />
          </label>
          <div className="row">
            <label>
              k
              <input type="number" min={1} max={maxK} value={k} onChange={(e) => setK(e.target.value)} />
            </label>
            {inputs.fusion &&
              FUSION_FIELDS.map((field) => (
                <label key={field.key}>
                  {field.label}
                  <input
                    type="number"
                    min={0}
                    step={field.step}
                    value={fusion[field.key] ?? ""}
                    placeholder="default"
                    onChange={(e) => setFusion({ ...fusion, [field.key]: e.target.value })}
                  />
                </label>
              ))}
            <button type="submit" className="primary" disabled={action.busy}>
              Search
            </button>
          </div>
        </form>
        <ErrorBox error={action.error} />
      </Section>
      {hits && (
        <Section title={`${hits.length} results in ${millis.toFixed(0)} ms`}>
          <table>
            <thead>
              <tr>
                <th>#</th>
                <th>ID</th>
                <th className="num">Score</th>
                <th>Metadata</th>
                <th />
              </tr>
            </thead>
            <tbody>
              {hits.map((h, i) => (
                <tr key={h.id}>
                  <td className="muted">{i + 1}</td>
                  <td>
                    <button type="button" className="link" onClick={() => openRecord(h.id)}>
                      {h.id}
                    </button>
                  </td>
                  <td className="num">{h.score.toFixed(4)}</td>
                  <td>
                    <JsonView value={h.metadata} />
                  </td>
                  <td>
                    <button type="button" onClick={() => moreLikeThis(h.id)} disabled={action.busy}>
                      More like this
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </Section>
      )}
    </>
  );
}
