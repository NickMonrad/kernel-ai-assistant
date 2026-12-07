# Memory cleanup: B Monday list probe (v3) save_memory

Owner asked: delete the save_memory entry the B Monday probe (list probe v3, turn 3) wrote; record what was removed.

Result: NOT FOUND. Nothing deleted.

Evidence (device 192.168.31.198:5555, debug app; read-only pull of kernel_db + WAL, 2026-12-07):
- Route log: `1796624410112|skill|save_memory|route=LLM_TOOL|success=true|outcome=SUCCESS` (events file `files/jandal_events.log`). The save arguments were not logged.
- `core_memories`: 0 rows. `episodic_memories`: 4 rows; all four created 1796627037563–1796627039182 ms, conversation `d204b22c-…`, which is the A Monday chat ("Here is a shopping list: Monday…"). Their `lastDistilledAt` 1796627039192 shows automatic end-of-chat distillation, not the B save.
- No row in any table of `kernel_db` has an integer timestamp in 1796624380000–1796624440000 (the B save window). `kiwi_memories`: 168 rows, all `jandal_persona`.
- `kernel_vectors.db`: vector tables (vec0) cannot be read on the host; their plain shadow tables have no hit for "Monday"/"Tuesday"/"Friday".
- Memory screen (Settings → Memory): Total 4 (Core 0, Episodic 4), the same 4 rows.

Decision: none of the 4 episodic rows is the B probe's write; deleting them would remove the A probe's data. Not deleted. Open question for the owner: the save_memory SUCCESS wrote no row I can find, so either it was dropped (a route bug), or it lives in a store not readable here.
