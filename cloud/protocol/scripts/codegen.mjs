#!/usr/bin/env node
/**
 * Generates TypeScript and Kotlin protocol types from
 * cloud/protocol/schema/samesame-cloud.schema.json.
 * Zero external dependencies; deterministic output.
 */
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const rootDir = path.resolve(__dirname, "..");
const schemaPath = path.join(rootDir, "schema", "samesame-cloud.schema.json");
const tsOutPath = path.join(rootDir, "generated", "ts", "protocol.ts");
const ktOutPath = path.join(rootDir, "generated", "kotlin", "CloudProtocol.kt");

const schema = JSON.parse(fs.readFileSync(schemaPath, "utf8"));
const defs = schema.$defs ?? {};

function refName(ref) {
  const parts = ref.split("/");
  return parts[parts.length - 1];
}

function toTsType(prop) {
  if (prop.$ref) return refName(prop.$ref);
  if (prop.const !== undefined) return JSON.stringify(prop.const);
  if (prop.enum) return prop.enum.map((v) => JSON.stringify(v)).join(" | ");
  switch (prop.type) {
    case "string":
      return "string";
    case "integer":
    case "number":
      return "number";
    case "boolean":
      return "boolean";
    case "array":
      return `${toTsType(prop.items)}[]`;
    default:
      return "unknown";
  }
}

function toKtType(prop) {
  if (prop.$ref) return refName(prop.$ref);
  if (prop.const !== undefined) return "String";
  if (prop.enum) return "String";
  switch (prop.type) {
    case "string":
      return "String";
    case "integer":
      return "Long";
    case "number":
      return "Double";
    case "boolean":
      return "Boolean";
    case "array":
      return `List<${toKtType(prop.items)}>`;
    default:
      return "String";
  }
}

function generateTs() {
  const lines = [
    "// GENERATED FILE - DO NOT EDIT DIRECTLY.",
    "// Source: cloud/protocol/schema/samesame-cloud.schema.json",
    "// Run: npm run codegen",
    "",
  ];

  for (const [name, def] of Object.entries(defs)) {
    if (def.type === "string" && def.enum) {
      lines.push(`export type ${name} = ${def.enum.map((v) => JSON.stringify(v)).join(" | ")};`);
      lines.push("");
      continue;
    }
    if (def.type === "object") {
      const req = new Set(def.required ?? []);
      lines.push(`export interface ${name} {`);
      for (const [propName, prop] of Object.entries(def.properties ?? {})) {
        const opt = req.has(propName) ? "" : "?";
        lines.push(`  ${propName}${opt}: ${toTsType(prop)};`);
      }
      lines.push("}");
      lines.push("");
    }
  }

  lines.push(
    "export type VaultClientMessage =",
    "  | VaultClientPing",
    "  | VaultClientCatalogPush",
    "  | VaultClientCatalogPull",
    "  | VaultClientNotePush",
    "  | VaultClientNotePull",
    "  | VaultClientNoteHeads",
    "  | VaultClientHeartbeat;",
    "export type VaultServerMessage =",
    "  | VaultServerPong",
    "  | VaultNoteChangedEvent",
    "  | VaultCatalogChangedEvent",
    "  | VaultEpochChangedEvent",
    "  | VaultCatalogPushAck",
    "  | VaultCatalogPullRes",
    "  | VaultNotePushAck",
    "  | VaultNotePullRes",
    "  | VaultNoteHeadsRes",
    "  | VaultServerHeartbeatAck",
    "  | VaultServerError;",
    "",
    "export type RoomClientMessage =",
    "  | RoomClientOp",
    "  | RoomClientPresence",
    "  | RoomClientPing;",
    "export type RoomServerMessage =",
    "  | RoomServerOp",
    "  | RoomServerAck",
    "  | RoomServerPresence",
    "  | RoomServerPeerEvent",
    "  | RoomServerState",
    "  | RoomServerPong",
    "  | RoomServerError;",
    ""
  );

  return lines.join("\n");
}

function generateKt() {
  const lines = [
    "// GENERATED FILE - DO NOT EDIT DIRECTLY.",
    "// Source: cloud/protocol/schema/samesame-cloud.schema.json",
    "// Run: npm run codegen",
    "package org.samesam.notes.cloud.protocol",
    "",
    "import kotlinx.serialization.SerialName",
    "import kotlinx.serialization.Serializable",
    "",
  ];

  for (const [name, def] of Object.entries(defs)) {
    if (def.type === "string" && def.enum) {
      lines.push("@Serializable");
      lines.push(`enum class ${name} {`);
      for (const val of def.enum) {
        const enumKey = val.toUpperCase().replace(/[^A-Z0-9]+/g, "_");
        lines.push(`    @SerialName(${JSON.stringify(val)}) ${enumKey},`);
      }
      lines.push("}");
      lines.push("");
      continue;
    }
    if (def.type === "object") {
      const req = new Set(def.required ?? []);
      const props = Object.entries(def.properties ?? {});
      lines.push("@Serializable");
      lines.push(`data class ${name}(`);
      props.forEach(([propName, prop], idx) => {
        const isReq = req.has(propName);
        const ktType = toKtType(prop);
        const comma = idx < props.length - 1 ? "," : "";
        if (prop.const !== undefined) {
          lines.push(`    val ${propName}: String = ${JSON.stringify(prop.const)}${comma}`);
        } else if (isReq) {
          lines.push(`    val ${propName}: ${ktType}${comma}`);
        } else {
          lines.push(`    val ${propName}: ${ktType}? = null${comma}`);
        }
      });
      lines.push(")");
      lines.push("");
    }
  }

  return lines.join("\n");
}

fs.mkdirSync(path.dirname(tsOutPath), { recursive: true });
fs.mkdirSync(path.dirname(ktOutPath), { recursive: true });
fs.writeFileSync(tsOutPath, generateTs(), "utf8");
fs.writeFileSync(ktOutPath, generateKt(), "utf8");
console.log(`Generated:\n  ${tsOutPath}\n  ${ktOutPath}`);
