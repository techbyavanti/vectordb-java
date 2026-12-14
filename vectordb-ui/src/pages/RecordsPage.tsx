import { useEffect, useState } from "react";
import type { FormEvent } from "react";
import type { VectorRecord } from "../api/types";
import { ErrorBox, JsonView, NeedCollection, Section, useAction } from "../components/common";
import type { PageProps } from "./PageProps";
import { RecordBrowser } from "./RecordBrowser";

const SHOWN_NUMBERS = 16;
const FALLBACK_MAX_BATCH = 1000;

export function RecordsPage({ client, collection, info, recordId, refresh }: PageProps) {
  const [id, setId] = useState(recordId ?? "");
  const [record, setRecord] = useState<VectorRecord | null>(null);
  const [fullVector, setFullVector] = useState(false);
  const [message, setMessage] = useState<string | null>(null);
  const [version, setVersion] = useState(0);
  const action = useAction();
  const name = collection?.name;

  async function load(target: string) {
    if (!name) {
      return;
    }
    setId(target);
    setMessage(null);
    setFullVector(false);
    setRecord(null);
    const r = await action.run(() => client.record(name, target));
    if (r) {
      setRecord(r);
    }
  }

  useEffect(() => {
    if (recordId) {
      setId(recordId);
      void load(recordId);
    }
    // Load only when another page opens a record; `load` changes on every render.
  }, [recordId, name]);

  if (!collection || !name) {
    return <NeedCollection />;
  }

  function submit(e: FormEvent) {
    e.preventDefault();
    void load(id.trim());
  }

  async function remove(target: string) {
    if (!window.confirm(`Delete record ${target} from ${name}?`)) {
      return;
    }
    const done = await action.run(() => client.deleteRecords(name!, [target]));
    if (done !== undefined) {
      setRecord(null);
      setMessage(`Record ${target} deleted.`);
      setVersion(version + 1);
      await refresh();
    }
  }

  const vector = record?.vector ?? [];
  return (
    <>
      <RecordBrowser
        client={client}
        collection={name}
        maxPageSize={info?.vectordb?.limits.maxBatch ?? FALLBACK_MAX_BATCH}
        version={version}
        open={(target) => void load(target)}
      />
      <Section title={`Get a record of ${name}`}>
        <form className="row" onSubmit={submit}>
          <label>
            Record ID
            <input value={id} onChange={(e) => setId(e.target.value)} required />
          </label>
          <button type="submit" className="primary" disabled={action.busy}>
            Get
          </button>
        </form>
        {message && <p className="ok">{message}</p>}
        <ErrorBox error={action.error} />
      </Section>
      {record && (
        <Section
          title={`Record ${record.id}`}
          actions={
            <button type="button" className="danger" onClick={() => void remove(record.id)} disabled={action.busy}>
              Delete
            </button>
          }
        >
          <h3>Text</h3>
          {record.text ? <p className="text">{record.text}</p> : <p className="muted">No text.</p>}
          <h3>Metadata</h3>
          <JsonView value={record.metadata ?? {}} />
          <h3>
            Vector ({vector.length} numbers){" "}
            {vector.length > SHOWN_NUMBERS && (
              <button type="button" className="link" onClick={() => setFullVector(!fullVector)}>
                {fullVector ? "show less" : "show all"}
              </button>
            )}
          </h3>
          <pre className="json">
            [{(fullVector ? vector : vector.slice(0, SHOWN_NUMBERS)).map((x) => x.toFixed(4)).join(", ")}
            {!fullVector && vector.length > SHOWN_NUMBERS ? ", …" : ""}]
          </pre>
        </Section>
      )}
    </>
  );
}
