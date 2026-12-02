const typeOf = (v) => (v === null ? "null" : Array.isArray(v) ? "array" : Number.isInteger(v) ? "integer" : typeof v);
const isType = (v, t) => t === typeOf(v) || (t === "number" && typeof v === "number");

export function validate(schema, value, root = schema, path = "$") {
  if (schema.$ref) return validate(root.$defs[schema.$ref.replace("#/$defs/", "")], value, root, path);
  const errs = [];
  const err = (m) => errs.push(`${path}: ${m}`);
  if (schema.type) {
    const types = [].concat(schema.type);
    if (!types.some((t) => isType(value, t))) return [`${path}: expected ${types.join("|")}, got ${typeOf(value)}`];
  }
  if ("const" in schema && value !== schema.const) err(`expected ${JSON.stringify(schema.const)}`);
  if (schema.enum && !schema.enum.includes(value)) err(`expected one of ${schema.enum.join(", ")}`);
  if (typeof value === "number" && "minimum" in schema && value < schema.minimum) err(`below ${schema.minimum}`);
  if (typeof value === "string") {
    if (schema.minLength && value.length < schema.minLength) err("too short");
    if (schema.pattern && !new RegExp(schema.pattern, "u").test(value)) err(`does not match ${schema.pattern}`);
  }
  if (Array.isArray(value)) {
    if (schema.minItems && value.length < schema.minItems) err(`needs at least ${schema.minItems} items`);
    if ("maxItems" in schema && value.length > schema.maxItems) err(`allows at most ${schema.maxItems} items`);
    if (schema.items) value.forEach((v, i) => errs.push(...validate(schema.items, v, root, `${path}[${i}]`)));
  }
  if (typeOf(value) === "object") {
    for (const k of schema.required ?? []) if (!(k in value)) err(`missing ${k}`);
    for (const [k, v] of Object.entries(value)) {
      if (schema.properties?.[k]) errs.push(...validate(schema.properties[k], v, root, `${path}.${k}`));
      else if (schema.additionalProperties === false) err(`unexpected key ${k}`);
    }
  }
  if (schema.oneOf) {
    const ok = schema.oneOf.filter((s) => validate(s, value, root, path).length === 0).length;
    if (ok !== 1) err(`matches ${ok} of the oneOf branches`);
  }
  if (schema.not && validate(schema.not, value, root, path).length === 0) err("matches a forbidden pattern");
  if (schema.if) {
    const branch = validate(schema.if, value, root, path).length === 0 ? schema.then : schema.else;
    if (branch) errs.push(...validate(branch, value, root, path));
  }
  return errs;
}
