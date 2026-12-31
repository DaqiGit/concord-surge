//! Lightweight Rust TS/TSX -> ES2020 transpiler powered by Oxc.

use std::path::Path;
use std::time::Instant;

use oxc_allocator::Allocator;
use oxc_codegen::Codegen;
use oxc_parser::Parser;
use oxc_semantic::SemanticBuilder;
use oxc_span::SourceType;
use oxc_transformer::{JsxOptions, JsxRuntime, TransformOptions, Transformer, TypeScriptOptions};
use serde::Serialize;

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TranspileResult {
    pub ok: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub code: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error_line: Option<u32>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error_column: Option<u32>,
    pub compile_ms: f64,
}

/// Convert a UTF-8 byte offset in `source` to 1-based `(line, column)`.
fn offset_to_line_col(source: &str, byte_offset: usize) -> (u32, u32) {
    let clamped = byte_offset.min(source.len());
    let mut line: u32 = 1;
    let mut col: u32 = 1;
    for (idx, ch) in source.char_indices() {
        if idx >= clamped {
            break;
        }
        if ch == '\n' {
            line += 1;
            col = 1;
        } else {
            col += 1;
        }
    }
    (line, col)
}

/// Transpile TypeScript/TSX/JavaScript source into ES2020 JavaScript executable by QuickJS-NG.
///
/// JSX elements compile via classic runtime into `__jsx(tag, props, ...children)` and `__Fragment`.
pub fn transpile(source: &str, is_tsx: bool) -> TranspileResult {
    let started = Instant::now();
    let allocator = Allocator::default();
    let source_type = if is_tsx {
        SourceType::tsx()
    } else {
        SourceType::ts()
    };
    let virtual_path = if is_tsx {
        Path::new("script.tsx")
    } else {
        Path::new("script.ts")
    };

    let parsed = Parser::new(&allocator, source, source_type).parse();
    if !parsed.diagnostics.is_empty() {
        let diag = &parsed.diagnostics[0];
        let (line, col) = diag
            .labels
            .first()
            .map(|l| offset_to_line_col(source, l.offset() as usize))
            .unwrap_or((1, 1));
        return TranspileResult {
            ok: false,
            code: None,
            error: Some(diag.message.to_string()),
            error_line: Some(line),
            error_column: Some(col),
            compile_ms: started.elapsed().as_secs_f64() * 1000.0,
        };
    }

    let mut program = parsed.program;
    let semantic_ret = SemanticBuilder::new().with_enum_eval(true).build(&program);
    if !semantic_ret.diagnostics.is_empty() {
        let diag = &semantic_ret.diagnostics[0];
        let (line, col) = diag
            .labels
            .first()
            .map(|l| offset_to_line_col(source, l.offset() as usize))
            .unwrap_or((1, 1));
        return TranspileResult {
            ok: false,
            code: None,
            error: Some(diag.message.to_string()),
            error_line: Some(line),
            error_column: Some(col),
            compile_ms: started.elapsed().as_secs_f64() * 1000.0,
        };
    }

    let mut options = TransformOptions::default();
    options.typescript = TypeScriptOptions {
        only_remove_type_imports: false,
        ..TypeScriptOptions::default()
    };
    options.jsx = JsxOptions {
        jsx_plugin: true,
        display_name_plugin: false,
        jsx_self_plugin: false,
        jsx_source_plugin: false,
        runtime: JsxRuntime::Classic,
        development: false,
        pure: false,
        pragma: Some("__jsx".to_string()),
        pragma_frag: Some("__Fragment".to_string()),
        ..JsxOptions::default()
    };

    let scoping = semantic_ret.semantic.into_scoping();
    let transform_ret = Transformer::new(&allocator, virtual_path, &options)
        .build_with_scoping(scoping, &mut program);

    if !transform_ret.diagnostics.is_empty() {
        let diag = &transform_ret.diagnostics[0];
        let (line, col) = diag
            .labels
            .first()
            .map(|l| offset_to_line_col(source, l.offset() as usize))
            .unwrap_or((1, 1));
        return TranspileResult {
            ok: false,
            code: None,
            error: Some(diag.message.to_string()),
            error_line: Some(line),
            error_column: Some(col),
            compile_ms: started.elapsed().as_secs_f64() * 1000.0,
        };
    }

    let code = Codegen::new().build(&program).code;
    TranspileResult {
        ok: true,
        code: Some(code),
        error: None,
        error_line: None,
        error_column: None,
        compile_ms: started.elapsed().as_secs_f64() * 1000.0,
    }
}
