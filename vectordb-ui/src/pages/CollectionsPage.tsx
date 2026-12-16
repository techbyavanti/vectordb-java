import { useState } from "react";
import type { FormEvent } from "react";
import { METRICS, STORAGES } from "../api/types";
import type { Metric, Storage } from "../api/types";
import { ErrorBox, Section, useAction } from "../components/common";
import { parseFieldList } from "../lib/fields";
import type { PageProps } from "./PageProps";

const NAME_PATTERN = /^[a-z0-9][a-z0-9_-]{0,63}$/; // CollectionNames.PATTERN on the server

export function CollectionsPage({ client, collections, collection, select, refresh }: PageProps) {
  const list = useAction();
  return (
    <>
      <Section
        title="Collections"
        actions={
          <button type="button" onClick={() => void list.run(refresh)} disabled={list.busy}>
            Reload
          </button>
        }
      >
        <ErrorBox error={list.error} />
        {collections.length === 0 ? (
          <p className="muted">No collections. Create one below.</p>
        ) : (
          <table>
            <thead>
              <tr>
                <th>Name</th>
                <th className="num">Dim</th>
                <th>Metric</th>
                <th>Storage</th>
                <th>Indexed fields</th>
                <th className="num">Records</th>
              </tr>
            </thead>
            <tbody>
              {collections.map((c) => (
                <tr
                  key={c.name}
                  className={c.name === collection?.name ? "selected" : undefined}
                  onClick={() => select(c.name)}
                >
                  <td>
                    <button type="button" className="link" onClick={() => select(c.name)}>
                      {c.name}
                    </button>
                  </td>
                  <td className="num">{c.dim}</td>
                  <td>{c.metric}</td>
                  <td>{c.storage}</td>
                  <td>{(c.indexedFields ?? []).join(", ") || <span className="muted">none</span>}</td>
                  <td className="num">{c.records.toLocaleString()}</td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </Section>
      {collection && <Maintenance {...{ client, name: collection.name, select, refresh }} />}
      <CreateForm {...{ client, select, refresh }} />
    </>
  );
}

function CreateForm({ client, select, refresh }: Pick<PageProps, "client" | "select" | "refresh">) {
  const [name, setName] = useState("");
  const [dim, setDim] = useState("768");
  const [metric, setMetric] = useState<Metric>("cosine");
  const [storage, setStorage] = useState<Storage>("float32");
  const [fields, setFields] = useState("");
  const action = useAction();

  async function submit(e: FormEvent) {
    e.preventDefault();
    const created = await action.run(async () => {
      if (!NAME_PATTERN.test(name)) {
        throw new Error("name: lowercase letters, digits, '_' and '-', at most 64, starting with a letter or digit");
      }
      return client.createCollection(name, Number(dim), metric, storage, parseFieldList(fields));
    });
    if (created) {
      await refresh();
      select(created.name);
      setName("");
    }
  }

  return (
    <Section title="Create a collection">
      <form className="row" onSubmit={(e) => void submit(e)}>
        <label>
          Name
          <input value={name} onChange={(e) => setName(e.target.value)} required placeholder="docs" />
        </label>
        <label>
          Dim
          <input type="number" min={1} max={65536} value={dim} onChange={(e) => setDim(e.target.value)} required />
        </label>
        <label>
          Metric
          <select value={metric} onChange={(e) => setMetric(e.target.value as Metric)}>
            {METRICS.map((m) => (
              <option key={m}>{m}</option>
            ))}
          </select>
        </label>
        <label>
          Storage
          <select value={storage} onChange={(e) => setStorage(e.target.value as Storage)}>
            {STORAGES.map((s) => (
              <option key={s}>{s}</option>
            ))}
          </select>
        </label>
        <label>
          Indexed fields (optional)
          <input value={fields} onChange={(e) => setFields(e.target.value)} placeholder="year, lang" />
        </label>
        <button type="submit" className="primary" disabled={action.busy}>
          Create
        </button>
      </form>
      <ErrorBox error={action.error} />
    </Section>
  );
}

interface MaintenanceProps extends Pick<PageProps, "client" | "select" | "refresh"> {
  name: string;
}

function Maintenance({ client, name, select, refresh }: MaintenanceProps) {
  const action = useAction();
  const [message, setMessage] = useState<string | null>(null);
  const [confirm, setConfirm] = useState("");

  async function perform(label: string, call: () => Promise<unknown>) {
    setMessage(null);
    const result = await action.run(call);
    if (result !== undefined) {
      setMessage(`${label}: done`);
      await refresh();
    }
  }

  async function remove() {
    const result = await action.run(async () => {
      await client.deleteCollection(name);
      return true;
    });
    if (result) {
      select(undefined);
      setConfirm("");
      await refresh();
    }
  }

  return (
    <Section title={`Collection ${name}`}>
      <div className="row">
        <button type="button" disabled={action.busy} onClick={() => void perform("Flush", () => client.flush(name))}>
          Flush
        </button>
        <button type="button" disabled={action.busy} onClick={() => void perform("Compact", () => client.compact(name))}>
          Compact
        </button>
        <span className="muted">Flush writes the memtable to a segment; compact merges segments.</span>
      </div>
      {message && <p className="ok">{message}</p>}
      <div className="row danger-zone">
        <label>
          Type <code>{name}</code> to delete the collection and all its records
          <input value={confirm} onChange={(e) => setConfirm(e.target.value)} placeholder={name} />
        </label>
        <button type="button" className="danger" disabled={confirm !== name || action.busy} onClick={() => void remove()}>
          Delete
        </button>
      </div>
      <ErrorBox error={action.error} />
    </Section>
  );
}
