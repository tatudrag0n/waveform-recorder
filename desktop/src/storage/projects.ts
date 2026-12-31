/**
 * Project persistence: metadata+audio in IndexedDB (audio as Float32Array
 * via structured clone), recent list + settings in localStorage.
 * Autosave writes the working project under a fixed id.
 */
import type { AppProject } from "../app/model";
import { snapshotProject } from "../app/model";

const DB_NAME = "utaite-wr25-desktop";
const STORE = "projects";
export const AUTOSAVE_ID = "__autosave__";

export interface ProjectRecord {
  id: string;
  name: string;
  updatedAt: number;
  project: AppProject;
}

function openDb(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const req = indexedDB.open(DB_NAME, 1);
    req.onupgradeneeded = () => { req.result.createObjectStore(STORE, { keyPath: "id" }); };
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });
}

async function tx<T>(mode: IDBTransactionMode, fn: (store: IDBObjectStore) => IDBRequest<T>): Promise<T> {
  const db = await openDb();
  return new Promise<T>((resolve, reject) => {
    const req = fn(db.transaction(STORE, mode).objectStore(STORE));
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  }).finally(() => db.close());
}

/** Strip analysis/processed caches before storing (recomputed on load). */
function storable(p: AppProject): AppProject {
  const copy = snapshotProject(p);
  for (const t of copy.tracks) for (const c of t.clips) { c.analysis = null; c.processedChannels = null; }
  return copy;
}

export async function saveProject(id: string, project: AppProject): Promise<void> {
  const rec: ProjectRecord = { id, name: project.name, updatedAt: Date.now(), project: storable(project) };
  await tx("readwrite", (s) => s.put(rec));
}
export async function loadProject(id: string): Promise<ProjectRecord | null> {
  return (await tx<ProjectRecord | undefined>("readonly", (s) => s.get(id))) ?? null;
}
export async function listProjects(): Promise<{ id: string; name: string; updatedAt: number }[]> {
  const all = await tx<ProjectRecord[]>("readonly", (s) => s.getAll());
  return all.filter((r) => r.id !== AUTOSAVE_ID)
    .map(({ id, name, updatedAt }) => ({ id, name, updatedAt }))
    .sort((a, b) => b.updatedAt - a.updatedAt);
}
export async function deleteProject(id: string): Promise<void> {
  await tx("readwrite", (s) => s.delete(id));
}
