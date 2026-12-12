// Runs the specification's own generator over a batch of cases, for DifferentialTest.
//
//   node run-generator.mjs <generate-filter-schema.mjs> <cases.json> <results.json>
//
// A case is {resource, options} for the JS API, or {resource, config} for a config file, which is
// read through the generator's own resolveOptions as `--config <config>` would. A result is the
// output as the CLI would write it, or the error the generator threw.
import { readFileSync, writeFileSync } from "node:fs";
import { pathToFileURL } from "node:url";

const [generatorPath, casesPath, resultsPath] = process.argv.slice(2);
const { generateFilterSchema, resolveOptions } = await import(pathToFileURL(generatorPath).href);

const results = JSON.parse(readFileSync(casesPath, "utf8")).map(({ resource, options, config }) => {
  try {
    const opts = config !== undefined ? resolveOptions({ config }, []).options : options;
    const { schema, capabilities, warnings } = generateFilterSchema(resource, opts);
    return {
      ok: true,
      schema: `${JSON.stringify(schema, null, 2)}\n`,
      capabilities: `${JSON.stringify(capabilities, null, 2)}\n`,
      warnings,
    };
  } catch (error) {
    return { ok: false, error: String(error?.message ?? error), name: error?.name ?? "Error" };
  }
});
writeFileSync(resultsPath, JSON.stringify(results));
