// Docusaurus still uses consumers that expect the domhandler exports removed
// in domutils 4. Keep those exports while using the patched upstream release.
export * from 'domutils-patched';
export { hasChildren, isCDATA, isComment, isDocument, isTag, isText } from 'domhandler';
