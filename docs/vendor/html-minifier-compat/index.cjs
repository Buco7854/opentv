// Docusaurus and html-webpack-plugin load this API through CommonJS.
exports.minify = async (html, options) => {
  const {minify} = await import('html-minifier');
  return minify(html, options);
};
