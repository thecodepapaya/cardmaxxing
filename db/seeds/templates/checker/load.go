package main

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"reflect"

	"github.com/jackc/pgx/v5"
)

// Load applies each pre file and then each seed file (TopLevelSeeds), each in
// its own transaction, and verifies that every registry sender and every library template is in
// the database with the same content.
func Load(ctx context.Context, url string, pre []string, seeds []string, lib *Library) error {
	conn, err := pgx.Connect(ctx, url)
	if err != nil {
		return err
	}
	defer conn.Close(ctx)
	for _, p := range append(append([]string(nil), pre...), seeds...) {
		sql, err := os.ReadFile(p)
		if err != nil {
			return err
		}
		if err := execTx(ctx, conn, string(sql)); err != nil {
			return fmt.Errorf("%s: %w", p, err)
		}
		fmt.Printf("applied %s\n", p)
	}

	for _, s := range lib.Registry.Senders {
		var issuer, kind string
		err := conn.QueryRow(ctx, `SELECT issuer_id, kind FROM senders WHERE id = $1`, s.ID).Scan(&issuer, &kind)
		if err != nil {
			return fmt.Errorf("sender %s: %w", s.ID, err)
		}
		if kind != s.Kind {
			return fmt.Errorf("sender %s: kind %s in database, %s in registry", s.ID, kind, s.Kind)
		}
		if issuer != s.IssuerID {
			return fmt.Errorf("sender %s: issuer %s in database, %s in registry (an issuer with the same name but another id exists)", s.ID, issuer, s.IssuerID)
		}
	}
	for _, t := range lib.Templates {
		var pattern, status, event string
		var senders []string
		var fieldsRaw []byte
		var version int64
		err := conn.QueryRow(ctx, `SELECT pattern, status, event_type, senders, fields::text, version FROM sms_templates WHERE id = $1`, t.ID).
			Scan(&pattern, &status, &event, &senders, &fieldsRaw, &version)
		if err != nil {
			return fmt.Errorf("template %s: %w", t.ID, err)
		}
		var fields, want any
		_ = json.Unmarshal(fieldsRaw, &fields)
		wb, _ := json.Marshal(t.Fields)
		_ = json.Unmarshal(wb, &want)
		if pattern != t.Pattern || status != t.Status || event != t.EventType || !reflect.DeepEqual(senders, t.Senders) || !reflect.DeepEqual(fields, want) {
			return fmt.Errorf("template %s differs in the database", t.ID)
		}
		if version < 1 {
			return fmt.Errorf("template %s: no version assigned", t.ID)
		}
	}
	var nSenders, nTemplates, nActive int
	var maxVersion int64
	if err := conn.QueryRow(ctx, `SELECT (SELECT count(*) FROM senders), count(*), count(*) FILTER (WHERE status = 'active'), coalesce(max(version), 0) FROM sms_templates`).
		Scan(&nSenders, &nTemplates, &nActive, &maxVersion); err != nil {
		return err
	}
	fmt.Printf("verified: %d registry senders and %d library templates present (database: %d senders, %d templates, %d active, dataset version %d)\n",
		len(lib.Registry.Senders), len(lib.Templates), nSenders, nTemplates, nActive, maxVersion)
	return nil
}

func execTx(ctx context.Context, conn *pgx.Conn, sql string) error {
	tx, err := conn.Begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback(ctx)
	// Simple protocol so a file with many statements runs as one script.
	if _, err := tx.Exec(ctx, sql, pgx.QueryExecModeSimpleProtocol); err != nil {
		return err
	}
	return tx.Commit(ctx)
}
