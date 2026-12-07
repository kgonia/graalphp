<?php
/**
 * WordPress bootstrap script for B1HttpMain --mode=freeze.
 *
 * Usage:
 *   java ... B1HttpMain --mode=freeze \
 *       --bootstrap-script=bench/wp-freeze/bootstrap.php \
 *       --resume-script=bench/wp-freeze/resume.php \
 *       --docroot=/path/to/wordpress ...
 *
 * This script runs ONCE at server startup. It loads the full WordPress
 * environment (wp-load.php -> wp-settings.php -> ~180 includes), then
 * the JVM freezes the entire PHP value graph into an immutable template.
 * Each HTTP request gets an isolated clone restored in a few milliseconds
 * instead of re-executing the bootstrap.
 *
 * After this script finishes, B1BootstrapSnapshot captures:
 *   - all user classes, functions, constants, included files
 *   - all PHP globals ($wp_filter, $wp_rewrite, $wp_roles, $wpdb, ...)
 *   - static properties and function statics
 *   - the full object graph (closures, references, COW arrays)
 *
 * The DB handle ($wpdb->dbh) is closed before freeze and re-opened on
 * each request by resume.php. This avoids freezing a live mysqli resource.
 */

// WordPress expects these to exist.
global $table_prefix, $wp_rewrite, $wp_filter, $wp_actions, $wp_roles;
global $wpdb, $wp_object_cache, $wp_scripts, $wp_styles;
global $wp_locale, $wp_taxonomies, $wp_post_types, $wp_registered_sidebars;
global $wp_registered_widgets, $wp_registered_widget_controls, $wp_registered_widget_updates;
global $wp, $wp_query, $wp_the_query, $wp_did_header;
global $timestart, $pagenow, $is_lynx, $is_gecko, $is_IE, $is_opera, $is_NS4, $is_safari, $is_chrome, $is_iphone;

// ABSPATH is set by wp-load.php. Point to the WordPress docroot.
// B1HttpMain sets the working directory from --docroot.
if (!defined('ABSPATH')) {
    define('ABSPATH', getcwd() . '/');
}

// Enable themes so template-loader.php renders full pages in resume.php.
if (!defined('WP_USE_THEMES')) {
    define('WP_USE_THEMES', true);
}

// WP_START_TIMESTAMP records the boot start for timers.
if (!defined('WP_START_TIMESTAMP')) {
    define('WP_START_TIMESTAMP', microtime(true));
}

$timestart = microtime(true);

// Load the WordPress stack.
require_once ABSPATH . 'wp-load.php';

// --- Pre-freeze cleanup ---

// Close the DB handle so the snapshot doesn't hold a live mysqli resource.
// resume.php will reconnect on each request.
if (isset($wpdb) && isset($wpdb->dbh) && $wpdb->dbh instanceof mysqli) {
    mysqli_close($wpdb->dbh);
    $wpdb->dbh = null;
    $wpdb->result = null;
    $wpdb->ready = false;
}

// Flush any output generated during bootstrap (wp-load may emit warnings).
while (ob_get_level() > 0) {
    ob_end_clean();
}
