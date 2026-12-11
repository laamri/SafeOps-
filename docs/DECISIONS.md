# Decisions

Status: Phase 0 skeleton. Nothing below is implemented. Section 5 defaults (D1–D15) are **assumptions**, not validated decisions. The identity choice is **pending the checkpoint**.

When a default is applied during Phase 1, log it here as:

`ID | decision | alternatives considered | why | how to change it`

## Pending checkpoint

| ID | Topic | Status |
|---|---|---|
| IDENTITY | One Keycloak realm + business-DB membership (recommended) vs per-organization accounts | WAITING FOR OWNER |

See `docs/gap-analysis.md` section 9 for code impact.

## Assumptions (not yet applied)

D1–D15 from the mission brief will be copied here as ASSUMPTIONS when Phase 1 starts, each with a reversal note (DB row or config, not scattered code).

## LEGAL_PLACEHOLDERS

Do not invent VAT, invoice legal mentions, law 09-08 / CNDP text, terms of service, or a processor agreement.

| ID | Placeholder | Where it will live | Status |
|---|---|---|---|
| L1 | VAT rate | billing config, marked TO BE VALIDATED | not created |
| L2 | Invoice legal mentions | billing config, marked TO BE VALIDATED | not created |
| L3 | Terms of service | config, marked TO BE VALIDATED | not created |
| L4 | Processor agreement | config, marked TO BE VALIDATED | not created |
| L5 | Law 09-08 / CNDP wording | not written; design note only: organization = controller, Tiko = processor, minimum data | not created |

Design note (not legal text): the organization is the data controller; Tiko is the processor; collect the minimum.
