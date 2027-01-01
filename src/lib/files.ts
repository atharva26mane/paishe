import { Directory } from 'expo-file-system';

/** Asks for a folder and saves the text there. False if he closed the folder picker. */
export async function saveTextFile(name: string, mime: string, text: string): Promise<boolean> {
  let dir: Directory;
  try {
    dir = await Directory.pickDirectoryAsync();
  } catch (e) {
    if (/cancel/i.test(String(e))) return false;
    throw e;
  }
  const f = dir.createFile(name, mime);
  await f.write(text);
  return true;
}
