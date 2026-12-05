import { rmSync } from 'node:fs';
import { join } from 'node:path';

export const SANDBOX_DIR = '.stryker-tmp';

/** Removes Stryker's sandbox from the workspace; safe to repeat and after a cancel or crash. */
export function cleanup(workspace) {
  rmSync(join(workspace, SANDBOX_DIR), { recursive: true, force: true, maxRetries: 3, retryDelay: 100 });
}
