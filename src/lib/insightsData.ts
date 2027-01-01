import { q } from './db';
import type { InsightTx } from './insights';

/** Payments in a date range, with the joined name, category and bank (for Insights). */
export function loadInsightTxs(from: number, to: number): Promise<InsightTx[]> {
  return q<InsightTx>(
    `SELECT t.id, t.type, t.amount_paise, t.occurred_at, t.merchant, t.bank, t.out_of_totals, t.held,
       COALESCE(j.group_key, t.name_key) AS eff_key, j.group_name AS group_name,
       c.name AS category_name, c.skip_totals AS category_skip
     FROM payments t
     LEFT JOIN categories c ON c.id = t.category_id
     LEFT JOIN name_joins j ON j.member_key = t.name_key
     WHERE t.occurred_at BETWEEN ? AND ?
     ORDER BY t.occurred_at DESC, t.id DESC`,
    [from, to],
  );
}
