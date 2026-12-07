<?php
/**
 * WordPress resume script for B1HttpMain --mode=freeze.
 *
 * Runs on every HTTP request after B1BootstrapSnapshot restores the
 * full post-bootstrap PHP state. The resume contract:
 *
 *   1. Reconnect $wpdb (the bootstrap closed its mysqli handle).
 *   2. Set $wp_did_header = true (skips wp-blog-header.php's require).
 *   3. Reset per-request timestamps.
 *   4. wp()          — parse the request, run the main query.
 *   5. template-loader.php — select and render the template.
 *
 * This matches the proven contract from bench/bootstrap-freeze/resume.php.
 */

global $wpdb, $wp_did_header, $timestart;

// --- Per-request re-initialization ---

// Fresh timestamps for this request.
$timestart = microtime(true);

// Reconnect the database: db_connect() opens a new mysqli handle.
if (isset($wpdb) && ($wpdb->dbh === null || $wpdb->ready === false)) {
    $wpdb->db_connect(false);
    $wpdb->result = null;
}

// Tell WordPress the blog header was already loaded.
$wp_did_header = true;

// --- WordPress request lifecycle ---

wp();
require_once ABSPATH . WPINC . '/template-loader.php';
