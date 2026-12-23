use kat_rx::{catalog,identify};

fn princeton()->Vec<i32>{
    let mut p=vec![-11700];
    for _ in 0..4{
        for c in "101001011001011010010110".chars(){if c=='1'{p.extend([1170,-390]);}else{p.extend([390,-1170]);}}
        p.extend([390,-11700]);
    }
    p
}

#[test]fn original_catalog_is_complete(){let protocols=catalog();println!("Catalog contains {} registered decoders",protocols.len());std::fs::write("catalog.json",serde_json::to_string_pretty(&protocols).unwrap()).unwrap();assert_eq!(protocols.len(),172);for name in ["Princeton","CAME","Nice FLO","VAG","PSA","Ford V0","HT680","PPA"]{assert!(protocols.iter().any(|p|p.name==name),"Missing {name}");}}
#[test]fn original_registry_recognizes_a_synthetic_fixed_code_format(){let found=identify(&princeton(),433_920_000,false).unwrap();assert!(found.iter().any(|r|r.name=="Princeton"),"{found:?}");}
#[test]fn no_payload_or_credentials_are_returned(){let json=serde_json::to_value(identify(&princeton(),433_920_000,false).unwrap()).unwrap();for entry in json.as_array().unwrap(){let keys=entry.as_object().unwrap().keys().map(String::as_str).collect::<Vec<_>>();assert_eq!(keys,vec!["bits","integrity","name"]);}}
#[test]fn malformed_input_and_noise_are_rejected(){assert!(identify(&[0],433_920_000,false).is_err());assert!(identify(&[i32::MIN],433_920_000,false).is_err());assert!(identify(&vec![100;32769],433_920_000,false).is_err());assert!(identify(&[41,-72,95,-18],433_920_000,false).unwrap().is_empty());}

#[test]fn distinct_fixed_formats_and_lengths_are_received(){
    for (name,te,gap,bits) in [("CAME",320,47,12),("CAME",320,76,24),("Nice FLO",700,36,12),("Nice FLO",700,36,24)]{
        let mut pulses=vec![-te*gap];
        for _ in 0..4{
            pulses.push(te);
            for bit in "101001011001011010010110".chars().take(bits){
                if bit=='1'{pulses.extend([-te*2,te]);}else{pulses.extend([-te,te*2]);}
            }
            pulses.push(-te*gap);
        }
        let found=identify(&pulses,433_920_000,false).unwrap();
        assert!(found.iter().any(|r|r.name==name&&r.bits==bits),"Expected {name}/{bits}, got {found:?}");
    }
}

/// Copies of a BMW/Mini V3 frame (`CC`, 64 bits and a check byte), 16.5 ms apart; for each: its check byte and how many bits of that came.
fn mini(copies:&[(u8,u32)])->Vec<i32>{
    let mut out:Vec<i32>=Vec::new();
    let mut push=|v:i32|match out.last_mut(){Some(l) if (*l>0)==(v>0)=>*l+=v,_=>out.push(v)};
    for &(check,came) in copies{
        push(-500);push(95);
        let (mut half,mut level)=(true,-1);
        let bits=|v:u64,n:u32|(0..n).rev().map(move|i|v>>i&1==1);
        for bit in bits(0xCC,8).chain(bits(0x080B_FBB3_760E_BAC0,64)).chain(bits(u64::from(check)>>(8-came),came)){
            if half||(level>0)!=bit{push(level*if half{95}else{190});half=false;level=-level}else{push(level*95);push(-level*95)}
        }
        if level>0{push(400)}
        push(-16_500);
    }
    out
}

/// The first copy of a press cut short or damaged does not decide what is said of it.
#[test]fn a_whole_copy_stands_for_the_press(){
    let said=|copies:&[(u8,u32)]|identify(&mini(copies),433_920_000,true).unwrap().into_iter().map(|r|(r.name,r.integrity)).collect::<Vec<_>>();
    let one=|what:&str|vec![("BMW/Mini V3".to_string(),what.to_string())];
    assert_eq!(said(&[(0x49,8),(0x49,8)]),one("CRC/check OK"));
    assert_eq!(said(&[(0x49,3),(0x49,7),(0x49,7)]),one("CRC/check OK"));
    assert_eq!(said(&[(0x41,8),(0x49,8)]),one("CRC/check OK"));
    assert_eq!(said(&[(0x49,3)]),one("Format match; no check in this frame"));
    assert!(said(&[(0x41,8),(0x41,8)]).is_empty(),"damaged");
}
