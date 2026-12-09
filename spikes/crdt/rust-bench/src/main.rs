mod automerge_b;
mod common;
mod loro_b;
mod probe;
mod yrs_b;

fn main() {
    let lib = std::env::args().nth(1).unwrap_or_default();
    let which = std::env::args().nth(2).unwrap_or_else(|| "all".into());
    if which == "fixture" || which == "verify" {
        let dir = std::env::args().nth(3).expect("dir");
        let f = |fx: bool| -> serde_json::Value {
            match (lib.as_str(), fx) {
                ("loro", true) => common::fixture::<loro_b::L>(&dir),
                ("loro", false) => common::verify::<loro_b::L>(&dir),
                ("yrs", true) => common::fixture::<yrs_b::Y>(&dir),
                ("yrs", false) => common::verify::<yrs_b::Y>(&dir),
                ("automerge", true) => common::fixture::<automerge_b::A>(&dir),
                ("automerge", false) => common::verify::<automerge_b::A>(&dir),
                _ => panic!("lib"),
            }
        };
        println!("{}", serde_json::to_string(&f(which == "fixture")).unwrap());
        return;
    }
    let out = match lib.as_str() {
        "loro" => loro_b::run(&which),
        "yrs" => yrs_b::run(&which),
        "automerge" => automerge_b::run(&which),
        "amprobe" => automerge_b::probe(),
        "richprobe" => probe::run(&which),
        _ => {
            eprintln!("usage: crdt-bench loro|yrs|automerge [all|load|typing|merge]");
            std::process::exit(2);
        }
    };
    println!("{}", serde_json::to_string_pretty(&out).unwrap());
}
